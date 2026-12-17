package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * Tax invoices made from rent bills, for people who work in billing without the rights of the sales statements. Sale invoices
 * are not opened here: of those a billing user sees only the figures on the dues list.
 */
@RestController @RequestMapping("/api/billing/invoices") @RequiredArgsConstructor @Transactional(readOnly = true)
public class BillingInvoiceController {
    private final QuotationRepo quotations;
    private final RentalBillRepo bills;
    private final RentalContractRepo contracts;
    private final PdfService pdf;
    private final AuditService audit;

    record Item(String description, String detail, String sac, BigDecimal qty, String uom, BigDecimal rate, BigDecimal amount) {}
    record InvoiceView(Long id, String refNo, LocalDate date, LocalDate dueDate, Long customerId, String clientName, String projectLocation, BigDecimal gstPercent,
                       BigDecimal subtotal, BigDecimal gst, BigDecimal total, List<Item> items, Long billId, Long contractId, String contractRef) {}

    @GetMapping("/{id}") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public InvoiceView get(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        Quotation q = rentInvoice(id, me);
        RentalBill b = bills.findByIdAndTenantId(q.getRentalBillId(), me.tenantId()).orElse(null);
        RentalContract c = b == null ? null : contracts.findByIdAndTenantId(b.getContractId(), me.tenantId()).orElse(null);
        return new InvoiceView(q.getId(), q.getRefNo(), q.getQuoteDate(), q.getDueDate(), q.getCustomerId(), q.getClientName(), q.getProjectLocation(), q.getGstPercent(),
                q.getSubtotal().setScale(2, RoundingMode.HALF_UP), q.getGstAmount(), q.getTotal().setScale(2, RoundingMode.HALF_UP),
                q.getItems().stream().map(i -> new Item(i.getEquipment(), i.getSpecification(), i.getHsn(), i.getQty(), i.getUom(), i.getUnitPrice(),
                        i.getAmount().setScale(2, RoundingMode.HALF_UP))).toList(),
                q.getRentalBillId(), c == null ? null : c.getId(), c == null ? null : c.getRefNo());
    }

    /** Same rule as the statements: ?inline=true is a preview (PDF "view"), otherwise a download (PDF "download"). */
    @GetMapping("/{id}/pdf") @Requires(module = AppModule.BILLING, right = Right.VIEW) @Transactional
    public ResponseEntity<byte[]> pdf(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestParam(defaultValue = "false") boolean inline) {
        if (!me.can(AppModule.PDF, inline ? Right.VIEW : Right.DOWNLOAD))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to " + (inline ? "view" : "download") + " (" + AppModule.PDF.label + ")");
        Quotation q = rentInvoice(id, me);
        if (!inline) audit.log(me, AppModule.PDF, "DOWNLOAD", "Quotation", q.getId(), q.getRefNo());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, (inline ? "inline" : "attachment") + "; filename=\"" + q.getRefNo().replaceAll("[^A-Za-z0-9_-]", "_") + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf.build(q, me.tenantId()));
    }

    private Quotation rentInvoice(Long id, AuthUser me) {
        return quotations.findByIdAndOwnerId(id, me.tenantId()).filter(q -> q.getRentalBillId() != null && DocType.of(q.getDocType()) == DocType.INVOICE)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rent invoice not found"));
    }
}
