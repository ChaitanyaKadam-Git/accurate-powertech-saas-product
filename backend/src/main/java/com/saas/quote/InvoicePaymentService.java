package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What has been settled on tax invoices, sale and rent alike. Every write first locks the invoice row, so two people cannot
 * both take the last of a balance.
 */
@Service @RequiredArgsConstructor @Transactional
public class InvoicePaymentService {
    private final InvoicePaymentRepo payments;
    private final QuotationRepo quotations;
    private final RentalDepositEntryRepo deposits;
    private final RentalBillRepo bills;
    private final RentalContractRepo contracts;
    private final CustomerRepo customers;
    private final AuditService audit;
    private final Clock clock;
    private final jakarta.persistence.EntityManager em;

    /** status: UNPAID, PART, PAID, or CREDIT when more was settled than the invoice is worth (the customer is owed money). */
    public record Money(BigDecimal total, BigDecimal settled, BigDecimal balance, String status, int daysOverdue) {}
    public record PaymentIn(LocalDate date, BigDecimal amount, BigDecimal tdsAmount, String mode, String reference, String note) {}
    public record Ledger(Long invoiceId, String refNo, LocalDate date, LocalDate dueDate, Long customerId, String clientName, boolean rentInvoice, Money money,
                         List<InvoicePayment> payments) {}
    public record Row(Long id, Long invoiceId, String invoiceRef, boolean rentInvoice, Long customerId, String customerName, LocalDate date, BigDecimal amount,
                      BigDecimal tdsAmount, String mode, String reference, String note, String source, String userName) {}

    // ------------------------------------------------------------------ figures
    public Money money(Quotation invoice) {
        return money(invoice, payments.findByQuotationIdOrderByPayDateAscIdAsc(invoice.getId()));
    }

    /** One query for the payments of many invoices. */
    public Map<Long, Money> moneyOf(Long tenantId, Collection<Quotation> invoices) {
        Map<Long, List<InvoicePayment>> by = new HashMap<>();
        if (!invoices.isEmpty())
            for (InvoicePayment p : payments.findByTenantIdAndQuotationIdIn(tenantId, invoices.stream().map(Quotation::getId).toList()))
                by.computeIfAbsent(p.getQuotationId(), k -> new ArrayList<>()).add(p);
        Map<Long, Money> out = new HashMap<>();
        for (Quotation q : invoices) out.put(q.getId(), money(q, by.getOrDefault(q.getId(), List.of())));
        return out;
    }

    private Money money(Quotation invoice, List<InvoicePayment> entries) {
        BigDecimal total = invoice.getTotal().setScale(2, RoundingMode.HALF_UP);
        BigDecimal settled = entries.stream().map(InvoicePayment::settles).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
        BigDecimal balance = total.subtract(settled);
        String status = balance.signum() < 0 ? "CREDIT" : balance.signum() == 0 ? "PAID" : settled.signum() > 0 ? "PART" : "UNPAID";
        LocalDate today = LocalDate.now(clock);
        LocalDate due = invoice.getDueDate() != null ? invoice.getDueDate() : invoice.getQuoteDate();     // no due date: due on the invoice date
        int overdue = balance.signum() > 0 && due != null && due.isBefore(today) ? (int) ChronoUnit.DAYS.between(due, today) : 0;
        return new Money(total, settled, balance, status, overdue);
    }

    public boolean hasPayments(Long invoiceId) { return payments.existsByQuotationId(invoiceId); }

    public Ledger ledger(AuthUser me, Long invoiceId) {
        Quotation q = invoice(invoiceId, me.tenantId(), false);
        return new Ledger(q.getId(), q.getRefNo(), q.getQuoteDate(), q.getDueDate(), q.getCustomerId(), q.getClientName(), q.getRentalBillId() != null, money(q),
                payments.findByQuotationIdOrderByPayDateAscIdAsc(q.getId()));
    }

    public List<Row> list(AuthUser me, LocalDate from, LocalDate to, Long customerId, String q) {
        Map<Long, Quotation> invoices = new HashMap<>();
        Map<Long, String> names = new HashMap<>();
        String needle = q == null ? "" : q.trim().toLowerCase();
        List<Row> out = new ArrayList<>();
        for (InvoicePayment p : payments.findByTenantIdOrderByPayDateDescIdDesc(me.tenantId())) {
            if (from != null && p.getPayDate().isBefore(from)) continue;
            if (to != null && p.getPayDate().isAfter(to)) continue;
            if (customerId != null && !customerId.equals(p.getCustomerId())) continue;
            Quotation inv = invoices.computeIfAbsent(p.getQuotationId(), id -> quotations.findByIdAndOwnerId(id, me.tenantId()).orElse(null));
            if (inv == null) continue;
            String name = p.getCustomerId() == null ? inv.getClientName()
                    : names.computeIfAbsent(p.getCustomerId(), id -> customers.findByIdAndTenantId(id, me.tenantId()).map(Customer::getName).orElse(inv.getClientName()));
            if (!needle.isEmpty() && !(s(inv.getRefNo()) + " " + s(name) + " " + s(p.getReference()) + " " + s(p.getNote())).toLowerCase().contains(needle)) continue;
            out.add(new Row(p.getId(), inv.getId(), inv.getRefNo(), inv.getRentalBillId() != null, p.getCustomerId(), name, p.getPayDate(), p.getAmount(), p.getTdsAmount(),
                    p.getMode(), p.getReference(), p.getNote(), p.getSource(), p.getUserName()));
        }
        return out;
    }

    // ------------------------------------------------------------------ writing
    /** Money received against a tax invoice. Amount and TDS together cannot exceed what is outstanding. */
    public InvoicePayment pay(AuthUser me, Long invoiceId, PaymentIn in) {
        Quotation q = invoice(invoiceId, me.tenantId(), true);
        BigDecimal amount = in.amount() == null ? BigDecimal.ZERO : in.amount(), tds = in.tdsAmount() == null ? BigDecimal.ZERO : in.tdsAmount();
        if (amount.signum() < 0 || amount.stripTrailingZeros().scale() > 2) throw bad("Amount must be zero or more, with at most two decimals");
        if (tds.signum() < 0 || tds.stripTrailingZeros().scale() > 2) throw bad("TDS must be zero or more, with at most two decimals");
        if (amount.add(tds).signum() <= 0) throw bad("Amount received, or TDS, must be more than zero");
        Money m = money(q);
        if (amount.add(tds).compareTo(m.balance()) > 0)
            throw RentalService.conflict(m.balance().signum() <= 0 ? q.getRefNo() + " has nothing outstanding."
                    : "Only Rs. " + m.balance().toPlainString() + " is outstanding on " + q.getRefNo() + ". Amount and TDS together cannot be more.");
        InvoicePayment p = entry(me, q, InvoicePayment.MANUAL, date(in.date()), amount, tds, in.mode(), in.reference(), in.note());
        payments.saveAndFlush(p);
        audit.log(me, AppModule.BILLING, "PAYMENT", "Quotation", q.getId(), q.getRefNo() + ": Rs. " + amount.toPlainString() + (tds.signum() > 0 ? " + TDS Rs. " + tds.toPlainString() : "")
                + " on " + p.getPayDate());
        return p;
    }

    /** Deposit of a rental contract kept against one of its invoices. The caller has already written the deposit entry. */
    public InvoicePayment fromDeposit(AuthUser me, RentalContract c, RentalDepositEntry e, Long invoiceId) {
        Quotation q = invoice(invoiceId, me.tenantId(), true);
        RentalBill b = q.getRentalBillId() == null ? null : bills.findByIdAndTenantId(q.getRentalBillId(), me.tenantId()).orElse(null);
        if (b == null || !b.getContractId().equals(c.getId())) throw bad("Choose an invoice of this contract: " + q.getRefNo() + " belongs elsewhere");
        Money m = money(q);
        if (e.getAmount().compareTo(m.balance()) > 0)
            throw RentalService.conflict("Only Rs. " + m.balance().max(BigDecimal.ZERO).toPlainString() + " is outstanding on " + q.getRefNo() + ".");
        InvoicePayment p = entry(me, q, InvoicePayment.DEPOSIT, e.getEntryDate(), e.getAmount(), BigDecimal.ZERO, "Deposit", c.getRefNo(),
                e.getNote() == null ? "From the deposit of " + c.getRefNo() : e.getNote());
        p.setDepositEntryId(e.getId());
        return payments.saveAndFlush(p);
    }

    /** Rent credit for an early return. It may take the invoice below zero: the customer is then owed the difference. */
    public InvoicePayment credit(AuthUser me, Quotation invoice, BigDecimal grossAmount, String note, Long billId) {
        Quotation q = invoice(invoice.getId(), me.tenantId(), true);
        InvoicePayment p = entry(me, q, InvoicePayment.RENT_CREDIT, LocalDate.now(clock), grossAmount, BigDecimal.ZERO, null, null, note);
        p.setBillId(billId);
        payments.saveAndFlush(p);
        audit.log(me, AppModule.BILLING, "RENT_CREDIT", "Quotation", q.getId(), q.getRefNo() + ": Rs. " + grossAmount.toPlainString() + ". " + note);
        return p;
    }

    /** Money given back to a customer who is in credit on the invoice. */
    public InvoicePayment refund(AuthUser me, Long invoiceId, PaymentIn in) {
        Quotation q = invoice(invoiceId, me.tenantId(), true);
        BigDecimal amount = in.amount() == null ? BigDecimal.ZERO : in.amount();
        if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) throw bad("Amount must be more than zero, with at most two decimals");
        BigDecimal credit = money(q).balance().negate();
        if (amount.compareTo(credit) > 0)
            throw RentalService.conflict(credit.signum() <= 0 ? q.getRefNo() + " is not in credit. There is nothing to refund."
                    : "Only Rs. " + credit.toPlainString() + " of credit is outstanding on " + q.getRefNo() + ".");
        InvoicePayment p = entry(me, q, InvoicePayment.REFUND, date(in.date()), amount, BigDecimal.ZERO, in.mode(), in.reference(), in.note());
        payments.saveAndFlush(p);
        audit.log(me, AppModule.BILLING, "REFUND", "Quotation", q.getId(), q.getRefNo() + ": Rs. " + amount.toPlainString() + " given back on " + p.getPayDate());
        return p;
    }

    /** Administrator only. A deposit settlement goes together with its deposit entry; a rent credit goes only with its bill. */
    public void delete(AuthUser me, Long paymentId) {
        InvoicePayment p = payments.findByIdAndTenantId(paymentId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found"));
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can delete a payment");
        if (InvoicePayment.RENT_CREDIT.equals(p.getSource()))
            throw RentalService.conflict("A rent credit belongs to the final bill of its contract. Reopen that bill to remove the credit.");
        // Locks are always taken contract first, invoice second (as when deposit is kept against an invoice).
        RentalDepositEntry e = InvoicePayment.DEPOSIT.equals(p.getSource()) && p.getDepositEntryId() != null ? deposits.findById(p.getDepositEntryId()).orElse(null) : null;
        RentalContract c = e == null ? null : contracts.lock(e.getContractId(), me.tenantId()).orElse(null);
        Quotation q = invoice(p.getQuotationId(), me.tenantId(), true);
        if (payments.findByIdAndTenantId(paymentId, me.tenantId()).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        if (c != null && c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("The contract of this deposit is closed. Its deposit entries can no longer change.");
        if (e != null) deposits.delete(e);
        payments.delete(p);
        payments.flush();
        audit.log(me, AppModule.BILLING, "PAYMENT_DELETE", "Quotation", q.getId(), q.getRefNo() + ": " + p.getSource().toLowerCase().replace('_', ' ') + " of Rs. "
                + p.getAmount().toPlainString() + " dated " + p.getPayDate() + " deleted");
    }

    /** The settlement made from a deposit entry goes when that entry is deleted. */
    public void deleteForDeposit(Long depositEntryId) {
        payments.deleteAll(payments.findByDepositEntryId(depositEntryId));
        payments.flush();
    }

    /** Rent credits a final bill gave are withdrawn when that bill is reopened; not once money was given back on them. */
    public void withdrawCredits(Long billId) {
        List<InvoicePayment> given = payments.findByBillIdAndSource(billId, InvoicePayment.RENT_CREDIT);
        for (InvoicePayment p : given)
            if (payments.existsByQuotationIdAndSource(p.getQuotationId(), InvoicePayment.REFUND))
                throw RentalService.conflict("A refund was recorded against the rent credit of this bill. An administrator must delete the refund entry before the bill can be reopened.");
        payments.deleteAll(given);
        payments.flush();
    }

    // ------------------------------------------------------------------ helpers
    /** The tax invoice, of this company; with its row locked when something is about to be written against it. */
    Quotation invoice(Long id, Long tenantId, boolean forWrite) {
        Quotation q = (forWrite ? quotations.lockByIdAndOwnerId(id, tenantId) : quotations.findByIdAndOwnerId(id, tenantId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found"));
        if (forWrite) em.refresh(q);
        if (DocType.of(q.getDocType()) != DocType.INVOICE) throw bad("Payments are recorded against tax invoices only. " + q.getRefNo() + " is not a tax invoice.");
        return q;
    }

    private InvoicePayment entry(AuthUser me, Quotation q, String source, LocalDate date, BigDecimal amount, BigDecimal tds, String mode, String reference, String note) {
        InvoicePayment p = new InvoicePayment();
        p.setTenantId(me.tenantId()); p.setQuotationId(q.getId()); p.setCustomerId(q.getCustomerId());
        p.setPayDate(date); p.setAmount(amount.setScale(2, RoundingMode.HALF_UP)); p.setTdsAmount(tds.setScale(2, RoundingMode.HALF_UP));
        p.setMode(GensetController.trim(mode, 40)); p.setReference(GensetController.trim(reference, 255)); p.setNote(GensetController.trim(note, 600));
        p.setSource(source);
        p.setUserId(me.userId()); p.setUserName(me.name()); p.setCreatedAt(Instant.now());
        return p;
    }

    private LocalDate date(LocalDate in) {
        LocalDate today = LocalDate.now(clock);
        if (in == null) return today;
        if (in.isAfter(today.plusDays(1))) throw bad("Date cannot be in the future");
        return in;
    }

    private static String s(String v) { return v == null ? "" : v; }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
