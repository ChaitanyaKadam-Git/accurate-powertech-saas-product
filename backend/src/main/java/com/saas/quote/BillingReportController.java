package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** The dues list and the billing to-do list. */
@RestController @RequestMapping("/api/billing") @RequiredArgsConstructor
public class BillingReportController {
    private final BillingReportService service;

    @GetMapping("/dues") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public BillingReportService.Dues dues(@AuthenticationPrincipal AuthUser me, @RequestParam(required = false) Long customerId,
                                          @RequestParam(defaultValue = "false") boolean overdueOnly, @RequestParam(required = false) String q) {
        return service.dues(me, customerId, overdueOnly, q);
    }

    @GetMapping("/todo") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public BillingReportService.Todo todo(@AuthenticationPrincipal AuthUser me) { return service.todo(me); }
}
