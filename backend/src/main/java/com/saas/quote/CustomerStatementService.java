package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * One customer's account: tax invoices on one side; payments, TDS and rent credits on the other; refunds back on the first.
 * It counts the same invoices as the dues list, so its closing balance up to today is what the customer owes there.
 */
@Service @RequiredArgsConstructor @Transactional(readOnly = true)
public class CustomerStatementService {
    private final CustomerRepo customers;
    private final BillingReportService report;
    private final InvoicePaymentRepo payments;
    private final RentalBillRepo bills;
    private final RentalContractRepo contracts;
    private final RentalService rentals;
    private final Clock clock;

    /** kind: INVOICE, PAYMENT, RENT_CREDIT or REFUND. debit raises what the customer owes; credit and tds lower it. */
    public record Line(LocalDate date, String kind, String ref, String description, BigDecimal debit, BigDecimal credit, BigDecimal tds, BigDecimal balance) {}
    public record Statement(Long customerId, String customerName, LocalDate from, LocalDate to, BigDecimal opening, List<Line> rows, BigDecimal closing,
                            BigDecimal depositHeld) {}

    private record Entry(LocalDate date, int order, long id, String kind, String ref, String description, BigDecimal debit, BigDecimal credit, BigDecimal tds) {
        BigDecimal effect() { return nz(debit).subtract(nz(credit)).subtract(nz(tds)); }
    }

    public Customer customer(AuthUser me, Long id) {
        return customers.findByIdAndTenantId(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
    }

    public Statement statement(AuthUser me, Long customerId, LocalDate from, LocalDate to) {
        Customer cu = customer(me, customerId);
        Long t = me.tenantId();
        LocalDate today = LocalDate.now(clock);
        if (to == null) to = today;
        if (from == null) from = LocalDate.of(today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1, 4, 1);
        if (from.isAfter(to)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "From date cannot be after the to date");

        List<Quotation> invoices = report.invoices(t).stream().filter(q -> customerId.equals(q.getCustomerId())).toList();
        List<Entry> entries = new ArrayList<>();
        for (Quotation q : invoices)
            entries.add(new Entry(q.getQuoteDate() == null ? today : q.getQuoteDate(), 0, q.getId(), "INVOICE", q.getRefNo(), describe(q, t),
                    q.getTotal().setScale(2, RoundingMode.HALF_UP), null, null));
        if (!invoices.isEmpty()) {
            Map<Long, String> refs = invoices.stream().collect(Collectors.toMap(Quotation::getId, Quotation::getRefNo));
            for (InvoicePayment p : payments.findByTenantIdAndQuotationIdIn(t, refs.keySet())) {
                String ref = refs.get(p.getQuotationId());
                String detail = join(p.getMode(), p.getReference());
                switch (p.getSource()) {
                    case InvoicePayment.REFUND -> entries.add(new Entry(p.getPayDate(), 1, p.getId(), "REFUND", ref, join("Refund", join(detail, p.getNote())), p.getAmount(), null, null));
                    case InvoicePayment.RENT_CREDIT -> entries.add(new Entry(p.getPayDate(), 1, p.getId(), "RENT_CREDIT", ref, nz(p.getNote(), "Rent credit"), null, p.getAmount(), null));
                    case InvoicePayment.DEPOSIT -> entries.add(new Entry(p.getPayDate(), 1, p.getId(), "PAYMENT", ref, join("Kept from deposit", p.getReference()), null, p.getAmount(), null));
                    default -> entries.add(new Entry(p.getPayDate(), 1, p.getId(), "PAYMENT", ref, join(detail, p.getNote()), null, p.getAmount(),
                            p.getTdsAmount() == null || p.getTdsAmount().signum() == 0 ? null : p.getTdsAmount()));
                }
            }
        }
        entries.sort(Comparator.comparing(Entry::date).thenComparing(Entry::order).thenComparing(Entry::id));

        BigDecimal opening = BigDecimal.ZERO.setScale(2), balance;
        for (Entry e : entries) if (e.date().isBefore(from)) opening = opening.add(e.effect());
        balance = opening;
        List<Line> rows = new ArrayList<>();
        for (Entry e : entries) {
            if (e.date().isBefore(from) || e.date().isAfter(to)) continue;
            balance = balance.add(e.effect());
            rows.add(new Line(e.date(), e.kind(), e.ref(), e.description(), e.debit(), e.credit(), e.tds(), balance));
        }
        BigDecimal held = BigDecimal.ZERO;
        for (RentalContract c : contracts.findByTenantIdOrderByIdDesc(t))
            if (customerId.equals(c.getCustomerId()) && c.statusValue() != RentalStatus.CLOSED) held = held.add(rentals.depositHeld(c.getId()));
        return new Statement(cu.getId(), cu.getName(), from, to, opening, rows, balance, held.setScale(2, RoundingMode.HALF_UP));
    }

    private String describe(Quotation q, Long tenantId) {
        if (q.getRentalBillId() != null) {
            RentalBill b = bills.findByIdAndTenantId(q.getRentalBillId(), tenantId).orElse(null);
            RentalContract c = b == null ? null : contracts.findByIdAndTenantId(b.getContractId(), tenantId).orElse(null);
            if (b != null) return "Rent" + (c == null ? "" : ", contract " + c.getRefNo()) + ", " + new RentBillCalculator.Period(b.getPeriodFrom(), b.getPeriodTo()).label()
                    + (b.isFinalBill() ? " (final bill)" : "");
        }
        return join("Tax invoice", q.getProjectLocation());
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    private static String nz(String v, String otherwise) { return v == null || v.isBlank() ? otherwise : v; }
    private static String join(String a, String b) {
        boolean ea = a == null || a.isBlank(), eb = b == null || b.isBlank();
        return ea ? (eb ? "" : b.trim()) : eb ? a.trim() : a.trim() + ", " + b.trim();
    }
}
