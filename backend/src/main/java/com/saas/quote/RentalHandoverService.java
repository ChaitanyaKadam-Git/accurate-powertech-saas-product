package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Dispatch and return of the genset on a rental contract. A record is first saved as a draft, photos are added to it, and
 * only "complete" checks the rules and moves the contract and the genset.
 */
@Service @RequiredArgsConstructor @Transactional
public class RentalHandoverService {
    static final int MAX_PHOTOS = 30;

    private final RentalService rentals;
    private final RentalReadingService readingService;
    private final RentalBillService bills;
    private final RentalContractRepo contracts;
    private final RentalHandoverRepo handovers;
    private final RentalHandoverPhotoRepo photos;
    private final GensetRepo gensets;
    private final StorageService storage;
    private final AuditService audit;
    private final java.time.Clock clock;

    public record Save(LocalDateTime at, BigDecimal hourMeter, Integer fuelPercent, List<HandoverChecklist.Line> checklist, String receivedBy,
                       String receivedPhone, String vehicleNo, String challanNo, String notes) {}
    public record View(Long id, String kind, LocalDateTime at, BigDecimal hourMeter, Integer fuelPercent, List<HandoverChecklist.Line> checklist,
                       String receivedBy, String receivedPhone, String vehicleNo, String challanNo, String notes, boolean completed,
                       Instant completedAt, boolean openingEntry, Long userId, String userName, List<RentalHandoverPhoto> photos) {}

    /** "dispatch" / "return" from the address, as the stored kind. */
    static String kind(String path) {
        if ("dispatch".equalsIgnoreCase(path)) return RentalHandover.DISPATCH;
        if ("return".equalsIgnoreCase(path)) return RentalHandover.RETURN;
        throw bad("Unknown handover: " + path);
    }

    public View view(Long contractId, String kind) {
        return handovers.findByContractIdAndKind(contractId, kind).map(h -> new View(h.getId(), h.getKind(), h.getAt(), h.getHourMeter(),
                h.getFuelPercent(), HandoverChecklist.read(h.getChecklistJson()), h.getReceivedBy(), h.getReceivedPhone(), h.getVehicleNo(),
                h.getChallanNo(), h.getNotes(), h.isCompleted(), h.getCompletedAt(), h.isOpeningEntry(), h.getUserId(), h.getUserName(),
                photos.findByHandoverIdOrderByIdAsc(h.getId()))).orElse(null);
    }

    public RentalHandover find(RentalContract c, String kind) {
        return handovers.findByContractIdAndKind(c.getId(), kind).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                (RentalHandover.DISPATCH.equals(kind) ? "Dispatch" : "Return") + " has not been recorded on this contract"));
    }

    /** Creates or updates the draft. On a completed record this is a correction: author or administrator only, and logged. */
    public void save(AuthUser me, Long contractId, String kind, Save in) {
        RentalContract c = lock(me, contractId);
        RentalStatus st = c.statusValue();
        RentalHandover h = handovers.findByContractIdAndKind(c.getId(), kind).orElse(null);
        boolean dispatch = RentalHandover.DISPATCH.equals(kind);
        if (st == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        if (h == null || !h.isCompleted()) {
            if (dispatch && st != RentalStatus.CONFIRMED) throw RentalService.conflict("Dispatch can be recorded only on a confirmed contract. This one is " + st.label.toLowerCase() + ".");
            if (!dispatch && st != RentalStatus.ON_RENT) throw RentalService.conflict("Return can be recorded only while the genset is on rent. This contract is " + st.label.toLowerCase() + ".");
        } else if (!me.admin() && !Objects.equals(h.getUserId(), me.userId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only " + h.getUserName() + " or an administrator can correct this record");
        }
        checkReadings(in.hourMeter(), in.fuelPercent(), h != null && h.isCompleted());
        List<HandoverChecklist.Line> lines;
        try { lines = HandoverChecklist.clean(in.checklist()); } catch (IllegalArgumentException e) { throw bad(e.getMessage()); }

        boolean correction = h != null && h.isCompleted();
        if (correction && ((in.at() != null && !in.at().equals(h.getAt())) || (in.hourMeter() != null && h.getHourMeter() != null && in.hourMeter().compareTo(h.getHourMeter()) != 0)))
            bills.guardHandoverCorrection(c, kind);
        BigDecimal oldMeter = h == null ? null : h.getHourMeter();
        Integer oldFuel = h == null ? null : h.getFuelPercent();
        if (h == null) {
            h = new RentalHandover();
            h.setContractId(c.getId()); h.setKind(kind); h.setCreatedAt(Instant.now());
            h.setUserId(me.userId()); h.setUserName(me.name());
        }
        if (correction) checkMeterOrder(c, kind, in.hourMeter());
        if (!dispatch && in.at() != null && (h.getAt() == null || !in.at().equals(h.getAt()))) bills.guardReturnDate(c, in.at().toLocalDate());
        if (in.at() != null && (h.getAt() == null || !in.at().equals(h.getAt()))) readingService.checkHandoverAt(c, kind, in.at());
        h.setAt(in.at() == null ? (h.getAt() == null ? LocalDateTime.now(clock).withNano(0) : h.getAt()) : in.at());
        h.setHourMeter(in.hourMeter()); h.setFuelPercent(in.fuelPercent());
        h.setChecklistJson(HandoverChecklist.write(lines));
        h.setReceivedBy(GensetController.trim(in.receivedBy(), 255)); h.setReceivedPhone(GensetController.trim(in.receivedPhone(), 40));
        h.setVehicleNo(GensetController.trim(in.vehicleNo(), 60)); h.setChallanNo(GensetController.trim(in.challanNo(), 60));
        h.setNotes(GensetController.trim(in.notes(), 2000));
        h.setUpdatedAt(Instant.now());
        if (!correction) { h.setUserId(me.userId()); h.setUserName(me.name()); }      // the draft belongs to whoever saved it last
        handovers.saveAndFlush(h);
        if (correction) {
            followMeter(me, c, kind, oldMeter, in.hourMeter());
            bills.ensure(c);                  // a corrected date can move the billing periods
            audit.log(me, AppModule.RENTALS, "CORRECT", "RentalContract", c.getId(), c.getRefNo() + " " + kind.toLowerCase() + ": hour meter "
                    + num(oldMeter) + " -> " + num(in.hourMeter()) + ", fuel " + oldFuel + "% -> " + in.fuelPercent() + "%");
        }
    }

    public void discard(AuthUser me, Long contractId, String kind) {
        RentalContract c = lock(me, contractId);
        RentalHandover h = find(c, kind);
        if (h.isCompleted()) throw RentalService.conflict("A completed " + kind.toLowerCase() + " cannot be discarded. Correct it instead.");
        remove(h);
    }


    private void remove(RentalHandover h) {
        for (RentalHandoverPhoto p : photos.findByHandoverIdOrderByIdAsc(h.getId())) { photos.delete(p); removeFile(p.getImageKey()); }
        handovers.delete(h);
        handovers.flush();
    }

    public void addPhoto(AuthUser me, Long contractId, String kind, MultipartFile file, String caption) throws IOException {
        RentalContract c = lock(me, contractId);
        if (c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        RentalHandover h = find(c, kind);
        evidenceGuard(me, h);
        if (photos.countByHandoverId(h.getId()) >= MAX_PHOTOS) throw bad("A " + kind.toLowerCase() + " can have at most " + MAX_PHOTOS + " photos");
        RentalHandoverPhoto p = new RentalHandoverPhoto();
        p.setHandoverId(h.getId());
        p.setImageKey(storage.save(me.tenantId(), file, 1600));
        p.setCaption(GensetController.trim(caption, 255));
        p.setUserId(me.userId()); p.setUserName(me.name()); p.setAt(Instant.now());
        photos.save(p);
        if (h.isCompleted()) audit.log(me, AppModule.RENTALS, "PHOTO", "RentalContract", c.getId(), c.getRefNo() + " " + kind.toLowerCase() + ": photo added after completion");
    }

    /** Photos of a completed dispatch or return are evidence: only its author or an administrator changes them. */
    private void evidenceGuard(AuthUser me, RentalHandover h) {
        if (h.isCompleted() && !me.admin() && !Objects.equals(h.getUserId(), me.userId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only " + h.getUserName() + " or an administrator can change the photos of this record");
    }

    public void deletePhoto(AuthUser me, Long contractId, String kind, Long photoId) {
        RentalContract c = lock(me, contractId);
        if (c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        RentalHandover h = find(c, kind);
        evidenceGuard(me, h);
        RentalHandoverPhoto p = photos.findByIdAndHandoverId(photoId, h.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found"));
        if (h.isCompleted() && photos.countByHandoverId(h.getId()) <= 1) throw RentalService.conflict("A completed " + kind.toLowerCase() + " keeps at least one photo.");
        photos.delete(p);
        removeFile(p.getImageKey());
        if (h.isCompleted()) audit.log(me, AppModule.RENTALS, "PHOTO", "RentalContract", c.getId(), c.getRefNo() + " " + kind.toLowerCase() + ": photo removed after completion"
                + (p.getCaption() == null ? "" : " (" + p.getCaption() + ")"));
    }

    /** Checks the rules, then moves the contract and the genset. */
    public void complete(AuthUser me, Long contractId, String kind, String overrideReason) {
        RentalContract c = lock(me, contractId);
        RentalHandover h = find(c, kind);
        boolean dispatch = RentalHandover.DISPATCH.equals(kind);
        if (h.isCompleted()) throw RentalService.conflict("This " + kind.toLowerCase() + " is already completed.");
        if (dispatch && c.statusValue() != RentalStatus.CONFIRMED) throw RentalService.conflict("Dispatch can be completed only on a confirmed contract.");
        if (!dispatch && c.statusValue() != RentalStatus.ON_RENT) throw RentalService.conflict("Return can be completed only while the genset is on rent.");
        checkReadings(h.getHourMeter(), h.getFuelPercent(), true);
        checkMeterOrder(c, kind, h.getHourMeter());
        if (h.getAt() == null) h.setAt(LocalDateTime.now(clock).withNano(0));
        readingService.checkHandoverAt(c, kind, h.getAt());
        if (!dispatch) bills.guardReturnDate(c, h.getAt().toLocalDate());
        if (photos.countByHandoverId(h.getId()) == 0) throw RentalService.conflict("Add at least one photo before completing the " + kind.toLowerCase() + ".");
        GensetUnit g = gensets.lock(c.getGensetId(), me.tenantId()).orElseThrow(() -> RentalService.conflict("The genset of this contract no longer exists."));

        if (dispatch) {
            String missing = c.getSignedOn() == null ? "The agreement is not marked as signed (signed on date is empty)."
                    : rentals.depositHeld(c.getId()).compareTo(c.getDepositRequired()) < 0
                    ? "Deposit held is Rs. " + num(rentals.depositHeld(c.getId())) + " of Rs. " + num(c.getDepositRequired()) + " required." : null;
            if (missing != null) {
                String reason = overrideReason == null ? "" : overrideReason.trim();
                if (!me.admin() || reason.isEmpty())
                    throw RentalService.conflict(missing + " Only an administrator can allow dispatch, with a written reason.");
                c.setOverrideReason(reason.length() > 600 ? reason.substring(0, 600) : reason);
                c.setOverrideBy(me.name());
                audit.log(me, AppModule.RENTALS, "OVERRIDE", "RentalContract", c.getId(), c.getRefNo() + ": dispatch allowed. " + missing + " Reason: " + c.getOverrideReason());
            }
            c.setStatus(RentalStatus.ON_RENT.name());
            g.setStatus(GensetStatus.ON_RENT.name());
            g.setLocation(GensetController.trim(c.getSiteAddress(), 255));
        } else {
            c.setStatus(RentalStatus.RETURNED.name());
            g.setStatus(GensetStatus.IN_SERVICE.name());      // checked in the yard before it is offered again
            g.setLocation(null);
        }
        g.setHourMeter(h.getHourMeter());
        g.setUpdatedAt(Instant.now());
        gensets.save(g);
        h.setCompleted(true); h.setCompletedAt(Instant.now()); h.setUserId(me.userId()); h.setUserName(me.name());
        if (h.getAt() == null) h.setAt(LocalDateTime.now(clock).withNano(0));
        c.setUpdatedAt(Instant.now());
        handovers.save(h);
        contracts.saveAndFlush(c);
        if (dispatch) bills.onDispatch(c); else bills.onReturn(c);
        audit.log(me, AppModule.RENTALS, dispatch ? "DISPATCH" : "RETURN", "RentalContract", c.getId(), c.getRefNo() + ": " + g.getCode()
                + ", hour meter " + num(h.getHourMeter()) + ", fuel " + h.getFuelPercent() + "%");
    }

    /** A rental that was already running when the company started using the software: on rent at once, no photo or deposit gate. */
    public void opening(AuthUser me, RentalContract c, BigDecimal openingHourMeter) {
        if (!GensetImportService.validMeter(openingHourMeter)) throw bad("Hour meter must be zero or more, with at most one decimal");
        rentals.confirm(me, c.getId());
        GensetUnit g = gensets.lock(c.getGensetId(), me.tenantId()).orElseThrow();
        RentalHandover h = new RentalHandover();
        h.setContractId(c.getId()); h.setKind(RentalHandover.DISPATCH);
        h.setAt(c.getStartDate().atStartOfDay());
        h.setHourMeter(openingHourMeter);
        h.setChecklistJson(HandoverChecklist.write(HandoverChecklist.clean(null)));
        h.setNotes("Already on rent when entered");
        h.setCompleted(true); h.setCompletedAt(Instant.now()); h.setOpeningEntry(true);
        h.setUserId(me.userId()); h.setUserName(me.name()); h.setCreatedAt(Instant.now()); h.setUpdatedAt(Instant.now());
        handovers.save(h);
        c.setStatus(RentalStatus.ON_RENT.name());
        c.setOpeningEntry(true);
        c.setUpdatedAt(Instant.now());
        g.setStatus(GensetStatus.ON_RENT.name());
        g.setLocation(GensetController.trim(c.getSiteAddress(), 255));
        g.setHourMeter(openingHourMeter);
        g.setUpdatedAt(Instant.now());
        gensets.save(g);
        contracts.saveAndFlush(c);
        audit.log(me, AppModule.RENTALS, "OPENING", "RentalContract", c.getId(), c.getRefNo() + ": " + g.getCode() + " already on rent since " + c.getStartDate()
                + ", hour meter " + num(openingHourMeter));
    }

    // ------------------------------------------------------------------ helpers
    /** The contract with its row locked, so two people completing or correcting at once go one after the other. */
    private RentalContract lock(AuthUser me, Long contractId) {
        return rentals.lock(contractId, me);
    }

    private static void checkReadings(BigDecimal meter, Integer fuel, boolean required) {
        if (meter == null ? required : !GensetImportService.validMeter(meter)) throw bad("Hour meter must be zero or more, with at most one decimal");
        if (fuel == null ? required : fuel < 0 || fuel > 100) throw bad("Fuel level must be between 0 and 100 percent");
    }

    /** The meter only goes up: the return is never below the last reading, the dispatch never above the first one after it. */
    private void checkMeterOrder(RentalContract c, String kind, BigDecimal meter) {
        readingService.checkHandoverMeter(c, kind, meter);
    }

    /** After a correction the genset's own meter follows, as long as it still shows the reading being corrected. */
    private void followMeter(AuthUser me, RentalContract c, String kind, BigDecimal oldMeter, BigDecimal newMeter) {
        boolean latest = RentalHandover.DISPATCH.equals(kind) ? c.statusValue() == RentalStatus.ON_RENT : c.statusValue() == RentalStatus.RETURNED;
        if (!latest || c.getGensetId() == null || oldMeter == null) return;
        gensets.lock(c.getGensetId(), me.tenantId()).ifPresent(g -> {
            if (g.getHourMeter() != null && g.getHourMeter().compareTo(oldMeter) == 0) { g.setHourMeter(newMeter); g.setUpdatedAt(Instant.now()); gensets.save(g); }
        });
    }

    private void removeFile(String key) {
        try { storage.delete(key); } catch (IOException | RuntimeException ignored) { }
    }

    static String num(BigDecimal v) { return v == null ? "-" : v.stripTrailingZeros().toPlainString(); }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
