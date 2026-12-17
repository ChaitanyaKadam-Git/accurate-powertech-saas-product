package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

/** Rent bills: one per contract per period, calculated from the contract and the readings, finalised into a tax invoice. */
@RestController @RequestMapping("/api/billing") @RequiredArgsConstructor
public class RentalBillController {
    private final RentalBillService service;

    @GetMapping("/bills") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public List<RentalBillService.Row> list(@AuthenticationPrincipal AuthUser me, @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Long contractId) {
        return service.list(me, status, contractId);
    }

    @GetMapping("/bills/{id}") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public RentalBillService.View get(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return service.view(id, me); }

    /** Makes every draft bill that is due by today. The daily job does the same at 06:00. */
    @PostMapping("/prepare") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public Map<String, Integer> prepare(@AuthenticationPrincipal AuthUser me) { return Map.of("created", service.prepare(me.tenantId(), me)); }

    record FinaliseIn(String lateReadingReason) {}
    record ReopenIn(String reason) {}

    @PostMapping("/bills/{id}/finalise") @Requires(module = AppModule.BILLING, right = Right.EDIT)
    public RentalBillService.View finalise(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody(required = false) FinaliseIn in) {
        return service.finalise(me, id, in == null ? null : in.lateReadingReason());
    }

    @PostMapping("/bills/{id}/reopen") @Requires(module = AppModule.BILLING, right = Right.EDIT)
    public RentalBillService.View reopen(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody(required = false) ReopenIn in) {
        return service.reopen(me, id, in == null ? null : in.reason());
    }

    @PostMapping("/bills/{id}/lines") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public RentalBillService.View addLine(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody RentalBillService.LineIn in) {
        return service.addLine(me, id, in);
    }

    @PutMapping("/bills/{id}/lines/{lineId}") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public RentalBillService.View updateLine(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long lineId,
                                             @RequestBody RentalBillService.LineIn in) {
        return service.updateLine(me, id, lineId, in);
    }

    @DeleteMapping("/bills/{id}/lines/{lineId}") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public RentalBillService.View deleteLine(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long lineId) {
        return service.deleteLine(me, id, lineId);
    }
}
