package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Hour-meter readings of a contract, and the one ordered list of meter values that billing works from. */
@Service @RequiredArgsConstructor @Transactional
public class RentalReadingService {
    private final RentalReadingRepo readings;
    private final RentalHandoverRepo handovers;
    private final RentalService rentals;
    private final GensetRepo gensets;
    private final StorageService storage;
    private final AuditService audit;
    private final Clock clock;
    private final jakarta.persistence.EntityManager em;

    public record In(LocalDateTime takenAt, BigDecimal hourMeter, Integer fuelPercent, String note, boolean meterChange, BigDecimal oldMeterFinal,
                     String meterChangeReason) {}
    public record ReadingView(Long id, LocalDateTime takenAt, BigDecimal hourMeter, Integer fuelPercent, String imageKey, String note, boolean meterChange,
                              BigDecimal oldMeterFinal, String meterChangeReason, Long userId, String userName, BigDecimal hoursSincePrevious, boolean locked) {}

    // ------------------------------------------------------------------ the meter over time
    /** Every known meter value of the contract: dispatch, site readings, return. */
    public List<MeterPoint> points(RentalContract c) {
        List<MeterPoint> out = new ArrayList<>();
        completed(c, RentalHandover.DISPATCH).ifPresent(h -> out.add(new MeterPoint(null, h.getAt(), h.getHourMeter(), false, false, null)));
        for (RentalReading r : readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId()))
            out.add(new MeterPoint(r.getId(), r.getTakenAt(), r.getHourMeter(), true, r.isMeterChange(), r.getOldMeterFinal()));
        completed(c, RentalHandover.RETURN).ifPresent(h -> out.add(new MeterPoint(null, h.getAt(), h.getHourMeter(), false, false, null)));
        return out;
    }

    /**
     * The meter values billing counts from. Where rent was billed outside the software up to a day, that day and its meter
     * value stand in for everything up to it.
     */
    public List<MeterPoint> timeline(RentalContract c) {
        List<MeterPoint> all = points(c);
        if (c.getBilledUpTo() == null || c.getBilledUpToMeter() == null) return all;
        List<MeterPoint> out = new ArrayList<>();
        out.add(new MeterPoint(null, c.getBilledUpTo().atTime(23, 59, 59), c.getBilledUpToMeter(), false, false, null));
        for (MeterPoint p : all) if (p.at().toLocalDate().isAfter(c.getBilledUpTo())) out.add(p);
        return out;
    }

    /** The last value on the meter now fitted, before any return: what the next reading cannot be below. */
    public BigDecimal latestMeter(RentalContract c) {
        MeterPoint p = lastBeforeReturn(c);
        return p == null ? null : p.meter();
    }

    private MeterPoint lastBeforeReturn(RentalContract c) {
        MeterPoint last = null;
        for (MeterPoint p : sitePoints(c)) last = p;
        return last;
    }

    /** Dispatch and site readings, without the return record. */
    private List<MeterPoint> sitePoints(RentalContract c) {
        List<MeterPoint> out = new ArrayList<>();
        completed(c, RentalHandover.DISPATCH).ifPresent(h -> out.add(new MeterPoint(null, h.getAt(), h.getHourMeter(), false, false, null)));
        for (RentalReading r : readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId()))
            out.add(new MeterPoint(r.getId(), r.getTakenAt(), r.getHourMeter(), true, r.isMeterChange(), r.getOldMeterFinal()));
        return out;
    }

    private java.util.Optional<RentalHandover> completed(RentalContract c, String kind) {
        return handovers.findByContractIdAndKind(c.getId(), kind).filter(h -> h.isCompleted() && h.getAt() != null && h.getHourMeter() != null);
    }

    public List<ReadingView> views(RentalContract c) {
        List<ReadingView> out = new ArrayList<>();
        MeterPoint prev = null;
        java.util.Map<Long, RentalReading> byId = new java.util.HashMap<>();
        for (RentalReading r : readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId())) byId.put(r.getId(), r);
        for (MeterPoint p : sitePoints(c)) {
            if (p.site()) {
                RentalReading r = byId.get(p.readingId());
                out.add(new ReadingView(r.getId(), r.getTakenAt(), r.getHourMeter(), r.getFuelPercent(), r.getImageKey(), r.getNote(), r.isMeterChange(),
                        r.getOldMeterFinal(), r.getMeterChangeReason(), r.getUserId(), r.getUserName(), prev == null ? null : p.hoursSince(prev),
                        usedByFinalBill(r.getId())));
            }
            prev = p;
        }
        return out;
    }

    /** A reading a finalised bill was worked out from can no longer be removed. */
    public boolean usedByFinalBill(Long readingId) {
        Long n = em.createQuery("select count(b) from RentalBill b where b.status = 'FINAL' and (b.openingReadingId = :r or b.closingReadingId = :r)", Long.class)
                .setParameter("r", readingId).getSingleResult();
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ writing
    public void add(AuthUser me, Long contractId, In in, MultipartFile file) throws IOException {
        RentalContract c = rentals.lock(contractId, me);
        if (c.statusValue() != RentalStatus.ON_RENT)
            throw RentalService.conflict("A reading can be added only while the genset is on rent. This contract is " + c.statusValue().label.toLowerCase() + ".");
        if (file == null || file.isEmpty()) throw bad("A photo of the hour meter is required");
        if (!GensetImportService.validMeter(in.hourMeter())) throw bad("Hour meter is required: zero or more, with at most one decimal");
        if (in.fuelPercent() != null && (in.fuelPercent() < 0 || in.fuelPercent() > 100)) throw bad("Fuel level must be between 0 and 100 percent");
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        LocalDateTime at = in.takenAt() == null ? now : in.takenAt().withNano(0);
        if (at.isAfter(now.plusDays(1))) throw bad("Reading date cannot be in the future");
        MeterPoint last = lastBeforeReturn(c);
        if (last == null) throw RentalService.conflict("This contract has no dispatch record.");
        if (at.isBefore(last.at()))
            throw bad(last.site() ? "Reading date cannot be before the previous reading (" + last.at().toLocalDate() + ")"
                    : "Reading date cannot be before the dispatch (" + last.at().toLocalDate() + ")");
        String reason = in.meterChangeReason() == null ? "" : in.meterChangeReason().trim();
        if (in.meterChange()) {
            if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can record that the hour meter was replaced");
            if (reason.isEmpty()) throw bad("Give the reason the hour meter was replaced");
            if (!GensetImportService.validMeter(in.oldMeterFinal())) throw bad("Last reading of the old meter is required: zero or more, with at most one decimal");
            if (in.oldMeterFinal().compareTo(last.meter()) < 0)
                throw bad("Last reading of the old meter (" + num(in.oldMeterFinal()) + ") cannot be below the previous reading (" + num(last.meter()) + ")");
        } else if (in.hourMeter().compareTo(last.meter()) < 0) {
            throw bad("Hour meter (" + num(in.hourMeter()) + ") is below the previous reading (" + num(last.meter()) + " on " + last.at().toLocalDate() + "). "
                    + (last.site() ? "If that reading was mistyped, delete it (its author or an administrator can) and enter this one again." : "Check the number on the meter."));
        }
        RentalReading r = new RentalReading();
        r.setContractId(c.getId());
        r.setTakenAt(at);
        r.setHourMeter(in.hourMeter());
        r.setFuelPercent(in.fuelPercent());
        r.setImageKey(storage.save(me.tenantId(), file, 1600));
        r.setNote(GensetController.trim(in.note(), 600));
        r.setMeterChange(in.meterChange());
        if (in.meterChange()) { r.setOldMeterFinal(in.oldMeterFinal()); r.setMeterChangeReason(reason.length() > 600 ? reason.substring(0, 600) : reason); }
        r.setUserId(me.userId()); r.setUserName(me.name()); r.setCreatedAt(Instant.now());
        readings.saveAndFlush(r);
        gensetFollows(me, c);
        audit.log(me, AppModule.RENTALS, in.meterChange() ? "METER_CHANGE" : "READING", "RentalContract", c.getId(), c.getRefNo() + ": hour meter " + num(in.hourMeter())
                + " on " + at.toLocalDate() + (in.meterChange() ? ", meter replaced, old meter ended at " + num(in.oldMeterFinal()) + ". " + reason : ""));
    }

    public void delete(AuthUser me, Long contractId, Long readingId) {
        RentalContract c = rentals.lock(contractId, me);
        RentalReading r = readings.findByIdAndContractId(readingId, c.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reading not found"));
        if (!me.admin() && !Objects.equals(r.getUserId(), me.userId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only " + r.getUserName() + " or an administrator can delete this reading");
        boolean adminAfterReturn = me.admin() && c.statusValue() == RentalStatus.RETURNED;       // a wrong site reading must stay removable until the contract closes
        if (c.statusValue() != RentalStatus.ON_RENT && !adminAfterReturn)
            throw RentalService.conflict(c.statusValue() == RentalStatus.RETURNED ? "After the return only an administrator can delete a reading." : "Readings can no longer be deleted on this contract.");
        if (adminAfterReturn && r.isMeterChange()) throw RentalService.conflict("The return meter was read on the replaced meter: this replacement can no longer be deleted.");
        if (usedByFinalBill(r.getId())) throw RentalService.conflict("A finalised bill was worked out from this reading. It cannot be deleted.");
        List<RentalReading> all = readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId());
        if (r.isMeterChange() && !all.get(all.size() - 1).getId().equals(r.getId()))
            throw RentalService.conflict("Readings were taken on the new meter after this replacement. Delete those first.");
        readings.delete(r);
        readings.flush();
        try { storage.delete(r.getImageKey()); } catch (IOException | RuntimeException ignored) { }
        if (c.statusValue() == RentalStatus.ON_RENT) gensetFollows(me, c);           // after the return the genset keeps the return meter
        audit.log(me, AppModule.RENTALS, "READING_DELETE", "RentalContract", c.getId(), c.getRefNo() + ": reading " + num(r.getHourMeter()) + " of "
                + r.getTakenAt().toLocalDate() + " by " + r.getUserName() + " deleted");
    }

    /** While on rent the genset's own meter shows the latest reading. */
    private void gensetFollows(AuthUser me, RentalContract c) {
        BigDecimal latest = latestMeter(c);
        if (latest == null || c.getGensetId() == null) return;
        gensets.lock(c.getGensetId(), me.tenantId()).ifPresent(g -> { g.setHourMeter(latest); g.setUpdatedAt(Instant.now()); gensets.save(g); });
    }

    // ------------------------------------------------------------------ rules the dispatch and return records share
    /** A dispatch or return date must fit the readings around it. */
    public void checkHandoverAt(RentalContract c, String kind, LocalDateTime at) {
        if (at == null) return;
        if (at.isAfter(LocalDateTime.now(clock).plusDays(1))) throw bad((RentalHandover.DISPATCH.equals(kind) ? "Dispatch" : "Return") + " date cannot be in the future");
        List<RentalReading> all = readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId());
        if (RentalHandover.DISPATCH.equals(kind)) {
            if (!all.isEmpty() && at.isAfter(all.get(0).getTakenAt())) throw bad("Dispatch date cannot be after the first reading (" + all.get(0).getTakenAt().toLocalDate() + ")");
            completed(c, RentalHandover.RETURN).ifPresent(r -> { if (at.isAfter(r.getAt())) throw bad("Dispatch date cannot be after the return"); });
        } else {
            completed(c, RentalHandover.DISPATCH).ifPresent(d -> { if (at.isBefore(d.getAt())) throw bad("Return date cannot be before the dispatch (" + d.getAt().toLocalDate() + ")"); });
            if (!all.isEmpty() && at.isBefore(all.get(all.size() - 1).getTakenAt()))
                throw bad("Return date cannot be before the last reading (" + all.get(all.size() - 1).getTakenAt().toLocalDate() + ")");
        }
    }

    /** A dispatch or return meter value must fit the readings around it. */
    public void checkHandoverMeter(RentalContract c, String kind, BigDecimal meter) {
        if (meter == null) return;
        List<RentalReading> all = readings.findByContractIdOrderByTakenAtAscIdAsc(c.getId());
        if (RentalHandover.RETURN.equals(kind)) {
            MeterPoint last = lastBeforeReturn(c);
            if (last != null && meter.compareTo(last.meter()) < 0)
                throw bad("Hour meter at return (" + num(meter) + ") is below the " + (last.site() ? "last reading (" : "hour meter at dispatch (") + num(last.meter()) + ")");
        } else {
            BigDecimal cap = !all.isEmpty() ? (all.get(0).isMeterChange() ? all.get(0).getOldMeterFinal() : all.get(0).getHourMeter())
                    : completed(c, RentalHandover.RETURN).map(RentalHandover::getHourMeter).orElse(null);
            if (cap != null && meter.compareTo(cap) > 0)
                throw bad("Hour meter at dispatch (" + num(meter) + ") is above the " + (all.isEmpty() ? "hour meter at return (" : "first reading (") + num(cap) + ")");
        }
    }

    static String num(BigDecimal v) { return v == null ? "-" : v.stripTrailingZeros().toPlainString(); }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
