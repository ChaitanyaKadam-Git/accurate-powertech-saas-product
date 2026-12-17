package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.List;

/** Payments, TDS, refunds: against any tax invoice of the company, from a sale or from rent. */
@RestController @RequestMapping("/api/billing") @RequiredArgsConstructor
public class InvoicePaymentController {
    private final InvoicePaymentService service;

    @GetMapping("/invoices/{id}/payments") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public InvoicePaymentService.Ledger ledger(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return service.ledger(me, id); }

    @PostMapping("/invoices/{id}/payments") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public InvoicePaymentService.Ledger pay(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody InvoicePaymentService.PaymentIn in) {
        service.pay(me, id, in);
        return service.ledger(me, id);
    }

    @PostMapping("/invoices/{id}/refunds") @Requires(module = AppModule.BILLING, right = Right.CREATE)
    public InvoicePaymentService.Ledger refund(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody InvoicePaymentService.PaymentIn in) {
        service.refund(me, id, in);
        return service.ledger(me, id);
    }

    @GetMapping("/payments") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public List<InvoicePaymentService.Row> list(@AuthenticationPrincipal AuthUser me,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long customerId, @RequestParam(required = false) String q) {
        return service.list(me, from, to, customerId, q);
    }

    /** Administrator only (checked in the service, so that another company's id still answers 404). */
    @DeleteMapping("/payments/{id}") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public void delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { service.delete(me, id); }
}
