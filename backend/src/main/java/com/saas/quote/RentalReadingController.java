package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** Hour-meter readings taken on site while a genset is on rent. Sent from a phone: one request carries the values and the photo. */
@RestController @RequestMapping("/api/rentals/{id}") @RequiredArgsConstructor
public class RentalReadingController {
    private final RentalReadingService service;
    private final RentalService rentals;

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
}
