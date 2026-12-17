package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

/** Hour-meter readings and diesel fills entered on site while a genset is on rent. Sent from a phone: one request carries the values and the photo. */
@RestController @RequestMapping("/api/rentals/{id}") @RequiredArgsConstructor @Transactional
public class RentalReadingController {
    private final RentalReadingService service;
    private final RentalService rentals;
    private final RentalFuelEntryRepo fuel;
    private final RentalHandoverRepo handovers;
    private final StorageService storage;
    private final AuditService audit;
    private final java.time.Clock clock;

    @PostMapping("/readings") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public List<RentalReadingService.ReadingView> add(@AuthenticationPrincipal AuthUser me, @PathVariable Long id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime takenAt,
            @RequestParam(required = false) BigDecimal hourMeter, @RequestParam(required = false) Integer fuelPercent,
            @RequestParam(required = false) String note, @RequestParam(defaultValue = "false") boolean meterChange,
            @RequestParam(required = false) BigDecimal oldMeterFinal, @RequestParam(required = false) String meterChangeReason,
            @RequestParam(value = "file", required = false) MultipartFile file) throws IOException {
        service.add(me, id, new RentalReadingService.In(takenAt, hourMeter, fuelPercent, note, meterChange, oldMeterFinal, meterChangeReason), file);
        return service.views(rentals.find(id, me));
    }

    @DeleteMapping("/readings/{readingId}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public List<RentalReadingService.ReadingView> delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long readingId) {
        service.delete(me, id, readingId);
        return service.views(rentals.find(id, me));
    }

    // ------------------------------------------------------------------ diesel filled by the owner
    @PostMapping("/fuel") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public List<RentalFuelEntry> addFuel(@AuthenticationPrincipal AuthUser me, @PathVariable Long id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate entryDate,
            @RequestParam(required = false) BigDecimal litres, @RequestParam(required = false) BigDecimal rate,
            @RequestParam(required = false) String note, @RequestParam(value = "file", required = false) MultipartFile file) throws IOException {
        RentalContract c = rentals.lock(id, me);
        if (!"OWNER".equals(c.getFuelBy())) throw RentalService.conflict("On this contract the customer buys the diesel. Fills are recorded only where the owner supplies it.");
        if (c.statusValue() != RentalStatus.ON_RENT)
            throw RentalService.conflict("A diesel fill can be added only while the genset is on rent. This contract is " + c.statusValue().label.toLowerCase() + ".");
        if (litres == null || litres.signum() <= 0 || litres.stripTrailingZeros().scale() > 2 || litres.compareTo(new BigDecimal("100000")) > 0)
            throw bad("Litres must be more than zero, with at most two decimals");
        if (rate == null || rate.signum() <= 0 || rate.stripTrailingZeros().scale() > 2 || rate.compareTo(new BigDecimal("10000")) > 0)
            throw bad("Rate per litre must be more than zero, with at most two decimals");
        LocalDate today = LocalDate.now(clock);
        LocalDate date = entryDate == null ? today : entryDate;
        if (date.isAfter(today.plusDays(1))) throw bad("Fill date cannot be in the future");
        LocalDate out = handovers.findByContractIdAndKind(c.getId(), RentalHandover.DISPATCH).filter(h -> h.getAt() != null).map(h -> h.getAt().toLocalDate()).orElse(null);
        if (out != null && date.isBefore(out)) throw bad("Fill date cannot be before the dispatch (" + out + ")");
        RentalFuelEntry e = new RentalFuelEntry();
        e.setContractId(c.getId()); e.setEntryDate(date); e.setLitres(litres); e.setRate(rate);
        e.setNote(GensetController.trim(note, 600));
        if (file != null && !file.isEmpty()) e.setImageKey(storage.save(me.tenantId(), file, 1600));
        e.setUserId(me.userId()); e.setUserName(me.name()); e.setCreatedAt(Instant.now());
        fuel.saveAndFlush(e);
        audit.log(me, AppModule.RENTALS, "DIESEL", "RentalContract", c.getId(), c.getRefNo() + ": " + litres.toPlainString() + " L at Rs. " + rate.toPlainString() + " on " + date);
        return fuel.findByContractIdOrderByEntryDateAscIdAsc(c.getId());
    }

    @DeleteMapping("/fuel/{entryId}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public List<RentalFuelEntry> deleteFuel(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long entryId) {
        RentalContract c = rentals.lock(id, me);
        RentalFuelEntry e = fuel.findByIdAndContractId(entryId, c.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Diesel fill not found"));
        if (!me.admin() && !Objects.equals(e.getUserId(), me.userId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only " + e.getUserName() + " or an administrator can delete this fill");
        if (c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        if (e.isLocked()) throw RentalService.conflict("This fill is on a finalised bill. It cannot be deleted.");
        fuel.delete(e);
        fuel.flush();
        try { storage.delete(e.getImageKey()); } catch (IOException | RuntimeException ignored) { }
        audit.log(me, AppModule.RENTALS, "DIESEL_DELETE", "RentalContract", c.getId(), c.getRefNo() + ": fill of " + e.getLitres().toPlainString() + " L on " + e.getEntryDate() + " deleted");
        return fuel.findByContractIdOrderByEntryDateAscIdAsc(c.getId());
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
