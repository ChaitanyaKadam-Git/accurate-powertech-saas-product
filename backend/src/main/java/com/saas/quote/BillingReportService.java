package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What is owed on tax invoices (sale and rent), and what in billing is waiting for somebody. */
@Service @RequiredArgsConstructor @Transactional(readOnly = true)
public class BillingReportService {
    /** A contract on rent counts as "no recent reading" after this many days without a meter value. */
    static final int READING_OVERDUE_DAYS = 35;

    private final QuotationRepo quotations;
    private final InvoicePaymentService payments;
    private final RentalBillRepo bills;
    private final RentalContractRepo contracts;
    private final CustomerRepo customers;
    private final GensetRepo gensets;
    private final UserRepo users;
    private final RentalReadingService readings;
    private final RentalBillService billService;
    private final Clock clock;

    public record DueRow(Long invoiceId, String refNo, LocalDate date, LocalDate dueDate, Long customerId, String customerName, Long billId, Long contractId, String contractRef,
                         boolean rentInvoice, BigDecimal total, BigDecimal settled, BigDecimal balance, int daysOverdue) {}
    public record Buckets(BigDecimal notDue, BigDecimal d1_30, BigDecimal d31_60, BigDecimal d61_90, BigDecimal over90) {}
    /** totalBalance is the sum of the rows, credits included; credit is what customers are owed (rows below zero), as a positive figure. */
    public record Dues(List<DueRow> rows, BigDecimal totalBalance, Buckets buckets, BigDecimal credit, LocalDate duesFromDate) {}
    public record ContractRef(Long contractId, String contractRef, String customerName, String gensetCode, LocalDate lastReading, Integer days) {}
    public record Todo(List<RentalBillService.Row> drafts, List<ContractRef> readingsOverdue, List<ContractRef> billingStartMissing) {}
    public record Tiles(long draftBills, BigDecimal overdueAmount, long readingsOverdue) {}

    /** The tax invoices that count for dues: dated on or after the company's dues-from date. */
    public List<Quotation> invoices(Long tenantId) {
        LocalDate from = users.findById(tenantId).map(AppUser::getDuesFromDate).orElse(null);
        return quotations.findByOwnerIdOrderByIdDesc(tenantId).stream()
                .filter(q -> DocType.of(q.getDocType()) == DocType.INVOICE)
                .filter(q -> from == null || q.getQuoteDate() == null || !q.getQuoteDate().isBefore(from)).toList();
    }

    public Dues dues(AuthUser me, Long customerId, boolean overdueOnly, String q) {
        Long t = me.tenantId();
        List<Quotation> all = invoices(t);
        Map<Long, InvoicePaymentService.Money> money = payments.moneyOf(t, all);
        Map<Long, String> names = new HashMap<>();
        for (Customer c : customers.findByTenantIdOrderByNameAsc(t)) names.put(c.getId(), c.getName());
        Map<Long, RentalContract> contractOfBill = new HashMap<>();
        String needle = q == null ? "" : q.trim().toLowerCase();
        List<DueRow> rows = new ArrayList<>();
        for (Quotation inv : all) {
            InvoicePaymentService.Money m = money.get(inv.getId());
            if (m.balance().signum() == 0) continue;
            if (customerId != null && !customerId.equals(inv.getCustomerId())) continue;
            if (overdueOnly && m.daysOverdue() <= 0) continue;
            RentalContract c = inv.getRentalBillId() == null ? null : contractOfBill.computeIfAbsent(inv.getRentalBillId(), id ->
                    bills.findByIdAndTenantId(id, t).flatMap(b -> contracts.findByIdAndTenantId(b.getContractId(), t)).orElse(null));
            String name = inv.getCustomerId() != null && names.containsKey(inv.getCustomerId()) ? names.get(inv.getCustomerId()) : inv.getClientName();
            if (!needle.isEmpty() && !((inv.getRefNo() == null ? "" : inv.getRefNo()) + " " + (name == null ? "" : name) + " " + (c == null ? "" : c.getRefNo()))
                    .toLowerCase().contains(needle)) continue;
            rows.add(new DueRow(inv.getId(), inv.getRefNo(), inv.getQuoteDate(), inv.getDueDate(), inv.getCustomerId(), name, inv.getRentalBillId(), c == null ? null : c.getId(),
                    c == null ? null : c.getRefNo(), inv.getRentalBillId() != null, m.total(), m.settled(), m.balance(), m.daysOverdue()));
        }
        rows.sort(Comparator.comparing(DueRow::daysOverdue).reversed().thenComparing(DueRow::invoiceId));
        BigDecimal total = BigDecimal.ZERO, credit = BigDecimal.ZERO;
        BigDecimal[] b = { BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO };
        for (DueRow r : rows) {
            total = total.add(r.balance());
            if (r.balance().signum() < 0) { credit = credit.subtract(r.balance()); continue; }
            int d = r.daysOverdue(), i = d <= 0 ? 0 : d <= 30 ? 1 : d <= 60 ? 2 : d <= 90 ? 3 : 4;
            b[i] = b[i].add(r.balance());
        }
        return new Dues(rows, total, new Buckets(b[0], b[1], b[2], b[3], b[4]), credit, users.findById(t).map(AppUser::getDuesFromDate).orElse(null));
    }

    @Transactional      // listing draft bills first brings them up to date
    public Todo todo(AuthUser me) {
        Long t = me.tenantId();
        LocalDate today = LocalDate.now(clock);
        Map<Long, String> names = new HashMap<>(), codes = new HashMap<>();
        List<ContractRef> overdue = new ArrayList<>(), noStart = new ArrayList<>();
        for (RentalContract c : contracts.findByTenantIdOrderByIdDesc(t)) {
            RentalStatus st = c.statusValue();
            if (st != RentalStatus.ON_RENT && st != RentalStatus.RETURNED) continue;
            String name = names.computeIfAbsent(c.getCustomerId(), id -> customers.findByIdAndTenantId(id, t).map(Customer::getName).orElse(""));
            String code = c.getGensetId() == null ? "" : codes.computeIfAbsent(c.getGensetId(), id -> gensets.findById(id).map(GensetUnit::getCode).orElse(""));
            if (c.isOpeningEntry() && c.getBilledUpTo() == null) { noStart.add(new ContractRef(c.getId(), c.getRefNo(), name, code, null, null)); continue; }
            if (st != RentalStatus.ON_RENT || !billService.load(c).terms().metered()) continue;     // readings matter where hours are billed
            List<MeterPoint> line = readings.timeline(c);
            if (line.isEmpty()) continue;
            LocalDate last = line.get(line.size() - 1).at().toLocalDate();
            int days = (int) ChronoUnit.DAYS.between(last, today);
            if (days >= READING_OVERDUE_DAYS) overdue.add(new ContractRef(c.getId(), c.getRefNo(), name, code, last, days));
        }
        overdue.sort(Comparator.comparing(ContractRef::days).reversed());
        return new Todo(billService.list(me, RentalBill.DRAFT, null), overdue, noStart);
    }

    @Transactional
    public Tiles tiles(AuthUser me) {
        Todo todo = todo(me);
        BigDecimal overdue = dues(me, null, true, null).rows().stream().map(DueRow::balance).filter(v -> v.signum() > 0).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Tiles(todo.drafts().size(), overdue, todo.readingsOverdue().size());
    }
}
