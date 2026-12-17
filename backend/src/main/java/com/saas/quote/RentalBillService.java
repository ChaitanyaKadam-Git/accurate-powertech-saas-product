package com.saas.quote;

import com.saas.quote.RentBillCalculator.Fill;
import com.saas.quote.RentBillCalculator.Line;
import com.saas.quote.RentBillCalculator.Period;
import com.saas.quote.RentBillCalculator.Terms;
import com.saas.quote.RentBillCalculator.Usage;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Rent bills of rental contracts: which bills a contract should have, what each one charges, and their life from draft to
 * final. A draft is worked out again from the contract, the readings and the diesel fills whenever it is looked at; only the
 * lines a person typed ("other" lines) are kept as they are.
 */
@Service @RequiredArgsConstructor @Transactional
public class RentalBillService {
    private final RentalBillRepo bills;
    private final RentalBillLineRepo lines;
    private final RentalContractRepo contracts;
    private final RentalHandoverRepo handovers;
    private final RentalReadingService readingService;
    private final RentalFuelEntryRepo fuel;
    private final GensetRepo gensets;
    private final CustomerRepo customers;
    private final UserRepo users;
    private final QuotationRepo quotations;
    private final AuditService audit;
    private final DocNumbering numbering;
    private final InvoicePaymentService payments;
    private final DocTemplateService docTemplates;
    private final Clock clock;
    private final jakarta.persistence.EntityManager em;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    public record InvoiceRef(Long id, String refNo) {}
    public record Row(Long id, Long contractId, String contractRef, String customerName, String gensetCode, LocalDate periodFrom, LocalDate periodTo,
                      boolean finalBill, String status, BigDecimal subtotal, BigDecimal total, boolean missingReading, InvoiceRef invoice,
                      BigDecimal balance, String payStatus) {}
    public record View(RentalBill bill, List<RentalBillLine> lines, String contractRef, Long contractId, String customerName, String gensetLabel,
                       String missingReading, BigDecimal gstPercent, BigDecimal gst, BigDecimal total, InvoiceRef invoice, List<String> actions) {}
    public record LineIn(String description, BigDecimal qty, String uom, BigDecimal rate) {}

    /** Everything about one contract that its bills are worked out from, read once. */
    record Ctx(RentalContract c, Terms terms, List<MeterPoint> timeline, MeterPoint returnPoint, LocalDate returnDate, List<Period> periods,
               List<RentalBill> all, GensetUnit genset, LocalDate today) {
        int indexOf(LocalDate periodFrom) {
            for (int i = 0; i < periods.size(); i++) if (periods.get(i).from().equals(periodFrom)) return i;
            return -1;
        }
        boolean returned() { return returnDate != null; }
        String gensetLabel() { return genset == null ? "genset" : genset.getCode() + " " + genset.getKva().stripTrailingZeros().toPlainString() + " kVA"; }
        String gensetCode() { return genset == null ? "the genset" : genset.getCode(); }
    }
    /** Where the running hours of a period start and end, or why that is not known yet. */
    record Close(MeterPoint opening, MeterPoint closing, String problem) {}
    record Calc(RentalBill bill, List<RentalBillLine> lines, String missingReading) {}

    // ------------------------------------------------------------------ which bills a contract has
    /** The first day billed here: the day after rent was billed by hand, else the day the genset went out. */
    public LocalDate billingStart(RentalContract c) {
        if (c.getBilledUpTo() != null) return c.getBilledUpTo().plusDays(1);
        if (c.isOpeningEntry()) return null;        // entered before billing existed: an administrator says where billing starts
        return dispatch(c) == null ? null : dispatch(c).getAt().toLocalDate();
    }

    private RentalHandover dispatch(RentalContract c) { return completed(c, RentalHandover.DISPATCH); }
    private RentalHandover completed(RentalContract c, String kind) {
        return handovers.findByContractIdAndKind(c.getId(), kind).filter(h -> h.isCompleted() && h.getAt() != null).orElse(null);
    }

    Ctx load(RentalContract c) {
        LocalDate today = LocalDate.now(clock);
        RentalStatus st = c.statusValue();
        RentalHandover back = st == RentalStatus.RETURNED || st == RentalStatus.CLOSED ? completed(c, RentalHandover.RETURN) : null;
        LocalDate returnDate = back == null ? null : back.getAt().toLocalDate();
        Terms terms = new Terms(c.getRentBasis(), c.getRentAmount(), c.getHoursIncluded(), c.getExtraHourRate(), c.getOperatorCharge(), c.getTransportCharge(),
                "OWNER".equals(c.getFuelBy()));
        List<MeterPoint> timeline = readingService.timeline(c);
        MeterPoint last = timeline.size() > 1 ? timeline.get(timeline.size() - 1) : null;
        MeterPoint returnPoint = back != null && last != null && !last.site() ? last : null;
        LocalDate start = st == RentalStatus.ON_RENT || back != null ? billingStart(c) : null;
        List<Period> periods = start == null ? List.of()
                : RentBillCalculator.periods(start, returnDate != null ? returnDate : terms.monthly() ? today.withDayOfMonth(today.lengthOfMonth()) : today);
        GensetUnit g = c.getGensetId() == null ? null : gensets.findByIdAndTenantId(c.getGensetId(), c.getTenantId()).orElse(null);
        return new Ctx(c, terms, timeline, returnPoint, returnDate, periods, bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(c.getId()), g, today);
    }

    /**
     * Makes the draft bills the contract should have by now and removes drafts whose period no longer exists (after a return or
     * a changed billing start). Month basis: a bill for every period that has begun, and the final bill once the genset is back.
     * Day basis: a bill for every period that has ended; the last period's bill is the final bill. Safe to call any number of times.
     */
    public int ensure(RentalContract c) {
        Ctx x = load(c);
        if (c.statusValue() != RentalStatus.ON_RENT && c.statusValue() != RentalStatus.RETURNED) return 0;
        record Want(Period p, boolean fin) {}
        List<Want> wanted = new ArrayList<>();
        int n = x.periods().size();
        for (int i = 0; i < n; i++) {
            Period p = x.periods().get(i);
            boolean lastOfReturned = x.returned() && i == n - 1;
            if (x.terms().monthly()) { if (x.returned() || !p.from().isAfter(x.today())) wanted.add(new Want(p, false)); }
            else if (!lastOfReturned && (x.returned() || p.to().isBefore(x.today()))) wanted.add(new Want(p, false));
            if (lastOfReturned) wanted.add(new Want(p, true));
        }
        boolean hasFinal = x.all().stream().anyMatch(RentalBill::isFinalBill);
        Instant now = Instant.now();
        for (RentalBill b : x.all()) {
            if (!b.isDraft()) continue;
            Want w = wanted.stream().filter(v -> v.fin() == b.isFinalBill() && v.p().from().equals(b.getPeriodFrom())).findFirst().orElse(null);
            if (w == null && !x.terms().monthly() && !b.isFinalBill() && !hasFinal && x.returned() && n > 0 && x.periods().get(n - 1).from().equals(b.getPeriodFrom())) {
                b.setFinalBill(true);                   // day basis: the bill of the period the genset came back in is the final bill
                hasFinal = true;
                w = new Want(x.periods().get(n - 1), true);
            }
            if (w == null) { bills.delete(b); continue; }
            if (!w.p().to().equals(b.getPeriodTo())) { b.setPeriodTo(w.p().to()); b.setUpdatedAt(now); bills.save(b); }
        }
        bills.flush();
        List<RentalBill> after = bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(c.getId());
        int created = 0;
        for (Want w : wanted) {
            if (after.stream().anyMatch(b -> b.isFinalBill() == w.fin() && b.getPeriodFrom().equals(w.p().from()))) continue;
            RentalBill b = new RentalBill();
            b.setTenantId(c.getTenantId()); b.setContractId(c.getId());
            b.setPeriodFrom(w.p().from()); b.setPeriodTo(w.p().to()); b.setFinalBill(w.fin());
            b.setCreatedAt(now); b.setUpdatedAt(now);
            bills.saveAndFlush(b);
            if (w.fin()) suggestShortfall(x, b);
            created++;
        }
        return created;
    }

    /** Customer buys the diesel and the tank came back emptier than it left: a line to price, or to remove. */
    private void suggestShortfall(Ctx x, RentalBill finalBill) {
        if (x.terms().ownerFuel() || x.genset() == null || x.genset().getTankLitres() == null) return;
        RentalHandover out = dispatch(x.c()), back = completed(x.c(), RentalHandover.RETURN);
        if (out == null || back == null || out.getFuelPercent() == null || back.getFuelPercent() == null || back.getFuelPercent() >= out.getFuelPercent()) return;
        BigDecimal litres = x.genset().getTankLitres().multiply(BigDecimal.valueOf(out.getFuelPercent() - back.getFuelPercent()))
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (litres.signum() <= 0) return;
        RentalBillLine l = new RentalBillLine();
        l.setBillId(finalBill.getId()); l.setPosition(1000); l.setKind(RentalBillLine.OTHER);
        l.setDescription("Diesel short at return: tank " + x.genset().getTankLitres().stripTrailingZeros().toPlainString() + " L, " + out.getFuelPercent()
                + "% at dispatch, " + back.getFuelPercent() + "% at return");
        l.setQty(litres); l.setUom("L"); l.setRate(null); l.setAmount(BigDecimal.ZERO.setScale(2));
        lines.saveAndFlush(l);
    }

    /** Every company contract that is out or just back: used by the "Prepare bills" button and the daily job. */
    public int prepare(Long tenantId, AuthUser actor) {
        int n = 0;
        List<Long> ids = em.createQuery("select c.id from RentalContract c where c.tenantId = :t and c.status in ('ON_RENT', 'RETURNED') order by c.id", Long.class)
                .setParameter("t", tenantId).getResultList();
        for (Long id : ids) n += ensure(lock(id, tenantId));
        if (n > 0) {
            String detail = n + " draft bill" + (n == 1 ? "" : "s") + " prepared";
            if (actor != null) audit.log(actor, AppModule.BILLING, "PREPARE", "RentalBill", null, detail);
            else audit.logSystem(tenantId, AppModule.BILLING, "PREPARE", detail);
        }
        return n;
    }

    public List<Long> tenantsWithRentals() {
        return em.createQuery("select distinct c.tenantId from RentalContract c where c.status in ('ON_RENT', 'RETURNED')", Long.class).getResultList();
    }

    /** Month basis bills rent ahead, so the first bill is due the day the genset goes out. Day basis waits for the period to end. */
    public void onDispatch(RentalContract c) { if (!"DAY".equals(c.getRentBasis())) ensure(c); }
    public void onReturn(RentalContract c) { ensure(c); }

    RentalContract lock(Long contractId, Long tenantId) {
        RentalContract c = contracts.lock(contractId, tenantId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rental contract not found"));
        em.refresh(c);
        return c;
    }

    // ------------------------------------------------------------------ what a bill charges
    /** The index of the period whose running hours and diesel the bill carries, or -1 for none; and the period it charges rent for. */
    private record Scope(Period rent, int usage, boolean transport) {}

    private Scope scope(Ctx x, RentalBill b) {
        int i = x.indexOf(b.getPeriodFrom());
        if (i < 0) return null;
        Period p = x.periods().get(i);
        if (x.terms().monthly()) return b.isFinalBill() ? new Scope(null, i, false) : new Scope(p, i - 1, i == 0 && x.c().getBilledUpTo() == null);
        boolean billedAlready = b.isFinalBill() && x.all().stream().anyMatch(o -> !o.isFinalBill() && !o.isDraft() && o.getPeriodFrom().equals(b.getPeriodFrom()));
        return billedAlready ? new Scope(null, -1, false) : new Scope(p, i, i == 0 && x.c().getBilledUpTo() == null);
    }

    /** The bill that carries the running hours of period k. */
    private RentalBill carrier(Ctx x, int k) {
        boolean last = x.returned() && k == x.periods().size() - 1;
        LocalDate from = x.terms().monthly() && !last ? (k + 1 < x.periods().size() ? x.periods().get(k + 1).from() : null) : x.periods().get(k).from();
        if (from == null) return null;
        boolean wantFinal = last;
        RentalBill other = null;
        for (RentalBill b : x.all()) if (b.getPeriodFrom().equals(from)) { if (b.isFinalBill() == wantFinal) return b; other = b; }
        return x.terms().monthly() ? null : other;
    }

    /**
     * Opening and closing meter of period u. Each period opens where the one before closed, so the hours of a contract are
     * counted once and only once; a period that is already on a final bill keeps the reading that bill used.
     */
    Close closeOf(Ctx x, int u, boolean late) {
        if (x.timeline().isEmpty()) return new Close(null, null, "This contract has no dispatch record.");
        MeterPoint open = x.timeline().get(0);
        for (int k = 0; k <= u; k++) {
            Period p = x.periods().get(k);
            boolean last = x.returned() && k == x.periods().size() - 1;
            RentalBill carrier = carrier(x, k);
            MeterPoint close = carrier != null && !carrier.isDraft() && carrier.getClosingMeter() != null ? stored(x, carrier) : null;
            if (close == null) close = last ? x.returnPoint() : RentBillCalculator.closingReading(x.timeline(), p.to()).orElse(null);
            if (close == null && k == u && late) close = RentBillCalculator.lateReading(x.timeline(), p.to()).orElse(null);
            if (close == null) return new Close(open, null, missing(x, p, k == u));
            if (k == u) return new Close(open, close, null);
            open = close;
        }
        return new Close(open, null, null);
    }

    private MeterPoint stored(Ctx x, RentalBill finalised) {
        if (finalised.getClosingReadingId() == null) return x.returnPoint();
        return x.timeline().stream().filter(p -> finalised.getClosingReadingId().equals(p.readingId())).findFirst().orElse(null);
    }

    private String missing(Ctx x, Period p, boolean own) {
        if (!own) return "The period " + p.label() + " before this one has no closing hour-meter reading yet (" + x.gensetCode() + ").";
        MeterPoint lastSite = null;
        for (MeterPoint m : x.timeline()) if (m.site()) lastSite = m;
        int w = RentBillCalculator.READING_WINDOW_DAYS;
        return "No hour-meter reading for " + x.gensetCode() + " between " + DAY.format(p.to().minusDays(w)) + " and " + DAY.format(p.to().plusDays(w))
                + ", so the running hours of " + p.label() + " cannot be billed. "
                + (lastSite == null ? "No reading has been taken on site yet." : "The last reading is of " + DAY.format(lastSite.at().toLocalDate()) + ".")
                + " Add a reading on the contract.";
    }

    /** Works a draft out again. Typed lines stay; calculated lines are replaced only when something changed. */
    Calc recalc(RentalBill b, Ctx x, boolean late) {
        Scope sc = scope(x, b);
        List<RentalBillLine> existing = lines.findByBillIdOrderByPositionAscIdAsc(b.getId());
        if (sc == null) return new Calc(b, existing, null);
        Usage usage = null;
        Close close = null;
        String missingReading = null;
        if (sc.usage() >= 0 && x.terms().metered()) {
            close = closeOf(x, sc.usage(), late);
            if (close.problem() == null) usage = RentBillCalculator.usage(x.terms(), x.periods().get(sc.usage()), x.timeline(), close.opening(), close.closing());
            else missingReading = close.problem();
        }
        List<Line> computed = RentBillCalculator.lines(x.terms(), sc.rent(), sc.transport(), usage, fills(x, b, sc), x.gensetLabel(), x.c().getRefNo());

        List<RentalBillLine> typed = existing.stream().filter(l -> RentalBillLine.OTHER.equals(l.getKind())).toList();
        List<RentalBillLine> old = existing.stream().filter(l -> !RentalBillLine.OTHER.equals(l.getKind())).toList();
        List<RentalBillLine> out = new ArrayList<>();
        if (same(old, computed)) out.addAll(old);
        else {
            lines.deleteAll(old);
            lines.flush();
            int pos = 0;
            for (Line l : computed) {
                RentalBillLine e = new RentalBillLine();
                e.setBillId(b.getId()); e.setPosition(++pos); e.setKind(l.kind()); e.setDescription(cut(l.description(), 255));
                e.setQty(l.qty()); e.setUom(l.uom()); e.setRate(l.rate()); e.setAmount(l.amount()); e.setFuelEntryId(l.fuelEntryId());
                out.add(lines.save(e));
            }
        }
        out.addAll(typed);

        Period up = sc.usage() >= 0 ? x.periods().get(sc.usage()) : null;
        b.setUsageFrom(up == null ? null : up.from());
        b.setUsageTo(up == null ? null : up.to());
        b.setOpeningMeter(usage == null ? null : usage.openingMeter());
        b.setClosingMeter(usage == null ? null : usage.closingMeter());
        b.setOpeningReadingId(usage == null ? null : close.opening().readingId());
        b.setClosingReadingId(usage == null ? null : close.closing().readingId());
        b.setHoursRun(usage == null ? null : usage.hoursRun());
        b.setHoursIncluded(usage == null ? null : usage.hoursIncluded());
        b.setExtraHours(usage == null ? null : usage.extraHours());
        b.setSubtotal(out.stream().map(RentalBillLine::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP));
        b.setCreditPreview(b.isFinalBill() ? creditTotal(x) : null);
        b.setUpdatedAt(Instant.now());
        bills.save(b);
        return new Calc(b, out, missingReading);
    }

    private static boolean same(List<RentalBillLine> old, List<Line> computed) {
        if (old.size() != computed.size()) return false;
        for (int i = 0; i < old.size(); i++) {
            RentalBillLine o = old.get(i);
            Line n = computed.get(i);
            if (!o.getKind().equals(n.kind()) || !o.getDescription().equals(cut(n.description(), 255)) || o.getQty().compareTo(n.qty()) != 0
                    || !Objects.equals(o.getUom(), n.uom()) || o.getRate() == null || o.getRate().compareTo(n.rate()) != 0
                    || o.getAmount().compareTo(n.amount()) != 0 || !Objects.equals(o.getFuelEntryId(), n.fuelEntryId())) return false;
        }
        return true;
    }

    /**
     * Diesel fills this bill charges: those not yet on a final bill, dated up to the end of its usage period, and not already
     * claimed by an earlier draft. A fill entered late therefore lands on the next bill that is still open.
     */
    private List<Fill> fills(Ctx x, RentalBill b, Scope sc) {
        if (!x.terms().ownerFuel() || sc.usage() < 0) return List.of();
        LocalDate upper = b.isFinalBill() ? null : x.periods().get(sc.usage()).to();
        LocalDate lower = null;
        for (RentalBill e : x.all()) {
            if (e.getId().equals(b.getId())) break;
            Scope es = e.isDraft() ? scope(x, e) : null;
            if (es != null && es.usage() >= 0) lower = x.periods().get(es.usage()).to();
        }
        List<Fill> out = new ArrayList<>();
        for (RentalFuelEntry f : fuel.findByContractIdOrderByEntryDateAscIdAsc(x.c().getId())) {
            if (f.getBillId() != null) continue;
            if (upper != null && f.getEntryDate().isAfter(upper)) continue;
            if (lower != null && !f.getEntryDate().isAfter(lower)) continue;
            out.add(new Fill(f.getId(), f.getEntryDate(), f.getLitres(), f.getRate()));
        }
        return out;
    }

    /** Rent credits a final bill will give for months invoiced beyond the return day, each with the GST of its invoice. */
    record PlannedCredit(RentalBill bill, Quotation invoice, RentBillCalculator.Credit credit, BigDecimal gross) {}

    List<PlannedCredit> plannedCredits(Ctx x) {
        List<PlannedCredit> out = new ArrayList<>();
        if (!x.returned() || !x.terms().monthly()) return out;
        for (RentalBill b : x.all()) {
            if (b.isFinalBill() || b.isDraft() || b.getInvoiceId() == null) continue;
            List<RentBillCalculator.Credit> cs = RentBillCalculator.credits(x.terms(), x.returnDate(), List.of(new Period(b.getPeriodFrom(), b.getPeriodTo())));
            if (cs.isEmpty()) continue;
            Quotation inv = quotations.findByIdAndOwnerId(b.getInvoiceId(), x.c().getTenantId()).orElse(null);
            if (inv == null) continue;
            BigDecimal pct = inv.getGstPercent() == null ? BigDecimal.ZERO : inv.getGstPercent();
            BigDecimal net = cs.get(0).net();
            out.add(new PlannedCredit(b, inv, cs.get(0), net.add(net.multiply(pct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP))));
        }
        return out;
    }

    private BigDecimal creditTotal(Ctx x) {
        BigDecimal sum = plannedCredits(x).stream().map(PlannedCredit::gross).reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.signum() == 0 ? null : sum;
    }

    // ------------------------------------------------------------------ reading bills
    public View view(Long billId, AuthUser me) {
        RentalBill b = bills.findByIdAndTenantId(billId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bill not found"));
        RentalContract c = lock(b.getContractId(), me.tenantId());
        // the bill was read before the lock: a finalise that committed meanwhile must be seen, or saving the draft would undo it
        if (!fresh(b)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bill not found");
        return view(b, load(c), me);
    }

    View view(RentalBill b, Ctx x, AuthUser me) {
        Calc k = b.isDraft() ? recalc(b, x, false) : new Calc(b, lines.findByBillIdOrderByPositionAscIdAsc(b.getId()), null);
        Quotation inv = b.getInvoiceId() == null ? null : quotations.findByIdAndOwnerId(b.getInvoiceId(), b.getTenantId()).orElse(null);
        BigDecimal pct = inv != null && inv.getGstPercent() != null ? inv.getGstPercent() : gstPercent(b.getTenantId());
        BigDecimal gst = b.getSubtotal().multiply(pct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        Customer cu = customers.findByIdAndTenantId(x.c().getCustomerId(), b.getTenantId()).orElse(null);
        return new View(b, k.lines(), x.c().getRefNo(), x.c().getId(), cu == null ? null : cu.getName(), x.gensetLabel(), k.missingReading(), pct, gst,
                b.getSubtotal().add(gst), inv == null ? null : new InvoiceRef(inv.getId(), inv.getRefNo()), actions(b, x, me));
    }

    /** What the signed-in person can do to the bill now (the screen shows exactly these buttons). */
    List<String> actions(RentalBill b, Ctx x, AuthUser me) {
        List<String> out = new ArrayList<>();
        if (b.isDraft()) {
            if (me.can(AppModule.BILLING, Right.CREATE)) out.add("LINES");
            boolean first = x.all().stream().filter(RentalBill::isDraft).findFirst().map(o -> o.getId().equals(b.getId())).orElse(false);
            if (first && me.can(AppModule.BILLING, Right.EDIT)) out.add("FINALISE");
        } else if (me.admin()) {
            RentalBill latest = null;
            for (RentalBill o : x.all()) if (!o.isDraft()) latest = o;
            if (latest != null && latest.getId().equals(b.getId()) && x.c().statusValue() != RentalStatus.CLOSED) out.add("REOPEN");
        }
        return out;
    }

    /** Reads the bill again from the database; false when it is gone. */
    private boolean fresh(RentalBill b) {
        try { em.refresh(b); return true; } catch (jakarta.persistence.EntityNotFoundException e) { return false; }
    }

    BigDecimal gstPercent(Long tenantId) { return users.findById(tenantId).map(AppUser::getRentGstPercent).orElse(new BigDecimal("18")); }

    public List<Row> list(AuthUser me, String status, Long contractId) {
        List<RentalBill> found;
        if (contractId != null) {
            RentalContract c = contracts.findByIdAndTenantId(contractId, me.tenantId()).orElse(null);
            found = c == null ? List.of() : bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(contractId);
        } else if (status != null && !status.isBlank()) found = bills.findByTenantIdAndStatusOrderByPeriodFromAscIdAsc(me.tenantId(), status.trim().toUpperCase());
        else found = bills.findByTenantIdOrderByPeriodFromDescIdDesc(me.tenantId());
        if (status != null && !status.isBlank()) found = found.stream().filter(b -> b.getStatus().equalsIgnoreCase(status.trim())).toList();
        Map<Long, Ctx> ctx = new HashMap<>();
        Map<Long, String> names = new HashMap<>();
        BigDecimal pct = gstPercent(me.tenantId());
        List<Row> out = new ArrayList<>();
        // Drafts are brought up to date while they are listed, under their contract's lock. Two lists read at the same moment
        // must take those locks in one order (contract id), or each ends up waiting for the other.
        List<Long> locked = found.stream().filter(RentalBill::isDraft).map(RentalBill::getContractId).distinct().sorted().toList();
        Map<Long, RentalContract> held = new HashMap<>();
        for (Long cid : locked) held.put(cid, lock(cid, me.tenantId()));
        // bills read before the locks may have been finalised or removed meanwhile: read them again before any draft is saved
        found = found.stream().filter(b -> !locked.contains(b.getContractId()) || fresh(b))
                .filter(b -> status == null || status.isBlank() || b.getStatus().equalsIgnoreCase(status.trim())).toList();
        for (Long cid : locked) ctx.put(cid, load(held.get(cid)));
        for (RentalBill b : found) {
            Ctx x = ctx.get(b.getContractId());
            if (x == null) ctx.put(b.getContractId(), x = load(contracts.findByIdAndTenantId(b.getContractId(), me.tenantId()).orElseThrow()));
            Calc k = b.isDraft() ? recalc(b, x, false) : new Calc(b, List.of(), null);
            Quotation inv = b.getInvoiceId() == null ? null : quotations.findByIdAndOwnerId(b.getInvoiceId(), me.tenantId()).orElse(null);
            BigDecimal p = inv != null && inv.getGstPercent() != null ? inv.getGstPercent() : pct;
            BigDecimal total = b.getSubtotal().add(b.getSubtotal().multiply(p).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
            Long cid = x.c().getCustomerId();
            String name = names.computeIfAbsent(cid, id -> customers.findByIdAndTenantId(id, me.tenantId()).map(Customer::getName).orElse(""));
            out.add(new Row(b.getId(), b.getContractId(), x.c().getRefNo(), name, x.genset() == null ? null : x.genset().getCode(), b.getPeriodFrom(), b.getPeriodTo(),
                    b.isFinalBill(), b.getStatus(), b.getSubtotal(), total, k.missingReading() != null, inv == null ? null : new InvoiceRef(inv.getId(), inv.getRefNo()),
                    inv == null ? null : payments.money(inv).balance(), inv == null ? null : payments.money(inv).status()));
        }
        return out;
    }

    // ------------------------------------------------------------------ draft to final, and back
    /**
     * Freezes the bill and, when there is something to charge, makes its tax invoice. Bills of a contract are finalised in
     * order. Where the month end has no reading, only an administrator may go on, with the first later reading and a reason.
     */
    public View finalise(AuthUser me, Long billId, String lateReadingReason) {
        RentalBill b = bills.findByIdAndTenantId(billId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bill not found"));
        RentalContract c = lock(b.getContractId(), me.tenantId());
        em.refresh(b);
        if (!b.isDraft()) throw RentalService.conflict("This bill is already finalised.");
        Ctx x = load(c);
        for (RentalBill o : x.all()) {
            if (o.getId().equals(b.getId())) break;
            if (o.isDraft()) throw RentalService.conflict("Finalise the bill for " + new Period(o.getPeriodFrom(), o.getPeriodTo()).label() + " first: bills of a contract are finalised in order.");
        }
        Scope sc = scope(x, b);
        if (sc == null) throw RentalService.conflict("The period of this bill no longer exists on the contract. Use Prepare bills and open the bill list again.");
        String reason = lateReadingReason == null ? "" : lateReadingReason.trim();
        boolean late = false;
        if (sc.usage() >= 0 && x.terms().metered()) {
            Close normal = closeOf(x, sc.usage(), false);
            if (normal.problem() != null) {
                if (!me.admin()) throw RentalService.conflict(normal.problem() + " If that is no longer possible, an administrator can finalise with the next reading.");
                Close later = closeOf(x, sc.usage(), true);
                if (later.problem() != null) throw RentalService.conflict(later.problem() + " There is no later reading to use either.");
                if (reason.isEmpty()) throw bad("Give the reason for finalising with a reading taken after the month-end window");
                late = true;
            }
        }
        Calc k = recalc(b, x, late);
        for (RentalBillLine l : k.lines())
            if (l.getAmount().signum() == 0) throw RentalService.conflict("Fill in the rate of the line \"" + l.getDescription() + "\", or remove it, before finalising.");
        if (b.getSubtotal().signum() < 0) throw RentalService.conflict("The bill adds up to less than zero. A credit is not billed here: remove or reduce the discount line.");
        b.setLateReadingReason(late ? cut(reason, 600) : null);
        b.setStatus(RentalBill.FINAL);
        b.setFinalisedBy(me.name());
        b.setFinalisedAt(Instant.now());
        Quotation inv = b.getSubtotal().signum() > 0 ? invoice(me, b, k.lines(), x) : null;
        b.setInvoiceId(inv == null ? null : inv.getId());
        b.setUpdatedAt(Instant.now());
        bills.saveAndFlush(b);
        for (RentalBillLine l : k.lines())
            if (l.getFuelEntryId() != null) fuel.findById(l.getFuelEntryId()).ifPresent(f -> { f.setBillId(b.getId()); fuel.save(f); });
        if (b.isFinalBill())        // months invoiced beyond the return day: the unused days go back to the customer as a credit on that invoice
            for (PlannedCredit pc : plannedCredits(x))
                payments.credit(me, pc.invoice(), pc.gross(), "Rent credit, early return (" + pc.credit().days() + (pc.credit().days() == 1 ? " day" : " days")
                        + ", " + pc.credit().unused().label() + "). Credit note to be issued by accounts.", b.getId());
        audit.log(me, AppModule.BILLING, "FINALISE", "RentalBill", b.getId(), c.getRefNo() + ", " + new Period(b.getPeriodFrom(), b.getPeriodTo()).label()
                + (b.isFinalBill() ? " (final bill)" : "") + ": " + (inv == null ? "nothing to charge, no invoice" : inv.getRefNo() + ", Rs. " + inv.getTotal().setScale(2, RoundingMode.HALF_UP).toPlainString())
                + (late ? ". Later reading used: " + reason : ""));
        return view(b, load(c), me);
    }

    /** A normal tax invoice in the INV series: one item per bill line, the company's rent GST and SAC code, due after the credit days. */
    private Quotation invoice(AuthUser me, RentalBill b, List<RentalBillLine> billLines, Ctx x) {
        RentalContract c = x.c();
        AppUser company = users.findById(b.getTenantId()).orElseThrow();
        Customer cu = customers.findByIdAndTenantId(c.getCustomerId(), b.getTenantId()).orElse(null);
        LocalDate today = LocalDate.now(clock), due = today.plusDays(company.getInvoiceCreditDays());
        DocTemplate t = docTemplates.defaultFor(b.getTenantId(), DocType.INVOICE, BusinessLine.GENSET);
        Quotation q = new Quotation();
        q.setOwnerId(b.getTenantId()); q.setCreatedBy(me.userId());
        q.setBusinessLine(BusinessLine.GENSET.name()); q.setDocType(DocType.INVOICE.name());
        q.setRentalBillId(b.getId());
        q.setTemplateId(t.getId()); q.setPdfTitle(t.getPdfTitle()); q.setShowCover(false); q.setShowLetter(false); q.setShowItemPrices(true);
        q.setCustomerId(c.getCustomerId());
        q.setClientName(cu == null ? "" : cu.getName());
        q.setClientAddress(cu == null ? null : cu.getAddress());
        q.setContactPerson(cu == null ? null : cu.getContactPerson());
        q.setPhone(cu == null ? null : cu.getPhone());
        q.setProjectLocation(cut(c.getSiteAddress(), 255));
        q.setCapacityKw(x.genset() == null ? BigDecimal.ZERO : x.genset().getKva());
        q.setQuoteDate(today); q.setDueDate(due);
        q.setGstPercent(company.getRentGstPercent());
        int sno = 0;
        for (RentalBillLine l : billLines) {
            QuoteItem i = new QuoteItem();
            i.setSno(++sno); i.setEquipment(l.getDescription()); i.setHsn(company.getRentSacCode());
            BigDecimal exact = l.getRate() == null ? null : l.getQty().multiply(l.getRate());
            if (exact != null && exact.compareTo(l.getAmount()) == 0) { i.setQty(l.getQty()); i.setUom(l.getUom()); i.setUnitPrice(l.getRate()); }
            else {      // the invoice multiplies quantity by rate: where that would not give the bill's rounded amount, the amount goes in as one lot
                i.setQty(BigDecimal.ONE); i.setUom("lot"); i.setUnitPrice(l.getAmount());
                i.setSpecification(l.getQty().stripTrailingZeros().toPlainString() + (l.getUom() == null ? "" : " " + l.getUom()) + " at " + (l.getRate() == null ? "-" : l.getRate().toPlainString()));
            }
            i.setQuotation(q);
            q.getItems().add(i);
        }
        int pos = 0;
        section(q, pos++, "BOM", "Items", null, "BULLETS");
        section(q, pos++, "OFFER", "Amount", null, "BULLETS");
        section(q, pos++, "TEXT", "Terms of payment", "Payable by " + DAY.format(due) + ".\nRental contract " + c.getRefNo() + ", " + x.gensetLabel() + ".", "BULLETS");
        for (QuoteSection s : docTemplates.sectionsOf(t))
            if ("TEXT".equals(s.getKind()) && s.getTitle() != null && s.getTitle().trim().equalsIgnoreCase("Bank details")) section(q, pos++, "TEXT", s.getTitle(), s.getContent(), s.getStyle());
        section(q, pos, "TEXT", "Declaration", "We declare that this invoice shows the actual charges for the rental described and that all particulars are true and correct.", "PARAGRAPH");
        q.setRefNo(numbering.nextRef(b.getTenantId(), DocType.INVOICE));
        return quotations.saveAndFlush(q);
    }

    private static void section(Quotation q, int position, String kind, String title, String content, String style) {
        QuoteSection s = new QuoteSection();
        s.setPosition(position); s.setKind(kind); s.setTitle(title); s.setContent(content); s.setStyle(style); s.setVisible(true);
        s.setQuotation(q);
        q.getSections().add(s);
    }

    /** Administrator only, latest finalised bill only: the invoice is withdrawn (its number is not used again) and the bill is a draft again. */
    public View reopen(AuthUser me, Long billId, String reason) {
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can reopen a finalised bill");
        RentalBill b = bills.findByIdAndTenantId(billId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bill not found"));
        RentalContract c = lock(b.getContractId(), me.tenantId());
        em.refresh(b);
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) throw bad("Give the reason for reopening the bill");
        if (b.isDraft()) throw RentalService.conflict("This bill is a draft already.");
        if (c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed. Its bills can no longer be reopened.");
        Ctx x = load(c);
        RentalBill latest = null;
        for (RentalBill o : x.all()) if (!o.isDraft()) latest = o;
        if (latest == null || !latest.getId().equals(b.getId())) throw RentalService.conflict("Only the latest finalised bill of a contract can be reopened.");
        String ref = null;
        if (b.isFinalBill()) payments.withdrawCredits(b.getId());
        if (b.getInvoiceId() != null) {
            Quotation inv = quotations.findByIdAndOwnerId(b.getInvoiceId(), b.getTenantId()).orElse(null);
            if (inv != null) {
                if (payments.hasPayments(inv.getId()))
                    throw RentalService.conflict("Payments or credits are recorded against " + inv.getRefNo() + ". They must be removed before its bill can be reopened.");
                ref = inv.getRefNo();
                numbering.retire(b.getTenantId(), ref, "Rent bill reopened: " + why, me.name());
                quotations.delete(inv);
                quotations.flush();
            }
        }
        for (RentalFuelEntry f : fuel.findByBillId(b.getId())) { f.setBillId(null); fuel.save(f); }
        b.setStatus(RentalBill.DRAFT); b.setInvoiceId(null); b.setFinalisedBy(null); b.setFinalisedAt(null); b.setLateReadingReason(null);
        b.setUpdatedAt(Instant.now());
        bills.saveAndFlush(b);
        audit.log(me, AppModule.BILLING, "REOPEN", "RentalBill", b.getId(), c.getRefNo() + ", " + new Period(b.getPeriodFrom(), b.getPeriodTo()).label()
                + (ref == null ? "" : ": invoice " + ref + " withdrawn") + ". Reason: " + why);
        return view(b, load(c), me);
    }

    /** A contract is closed only when nothing is left to bill on it. */
    public void closeGuard(RentalContract c) {
        if (c.isOpeningEntry() && c.getBilledUpTo() == null)
            throw RentalService.conflict("This rental was entered as already running and has no billing start yet. An administrator sets it on the contract "
                    + "(billed up to date and hour meter); then the contract can be closed.");
        ensure(c);
        long drafts = bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(c.getId()).stream().filter(RentalBill::isDraft).count();
        if (drafts > 0) throw RentalService.conflict(drafts + (drafts == 1 ? " bill of this contract is" : " bills of this contract are")
                + " still draft. Finalise the bills before closing the contract.");
    }

    /** What still stands open on a contract, in words: draft bills with something on them and invoices with a balance. */
    public List<String> openItems(RentalContract c) {
        List<String> out = new ArrayList<>();
        if (c.statusValue() == RentalStatus.ON_RENT || c.statusValue() == RentalStatus.RETURNED) ensure(c);
        Ctx x = load(c);
        for (RentalBill b : x.all()) {
            if (b.isDraft()) {
                Calc k = recalc(b, x, false);
                if (!k.lines().isEmpty()) out.add("draft bill for " + new Period(b.getPeriodFrom(), b.getPeriodTo()).label() + (b.isFinalBill() ? " (final bill)" : ""));
            } else if (b.getInvoiceId() != null) {
                Quotation inv = quotations.findByIdAndOwnerId(b.getInvoiceId(), b.getTenantId()).orElse(null);
                if (inv == null) continue;
                BigDecimal bal = payments.money(inv).balance();
                if (bal.signum() > 0) out.add(inv.getRefNo() + " with Rs. " + bal.toPlainString() + " outstanding");
            }
        }
        return out;
    }

    /**
     * A return may not be dated inside what a finalised bill has already invoiced and no credit can give back: on day basis,
     * days after the return; on month basis with extra hours, the running hours of the month the return falls in (they were
     * closed by the next month's bill, and the final bill would charge them again). Reopening those bills first lets it through.
     */
    public void guardReturnDate(RentalContract c, LocalDate returnDay) {
        Terms t = new Terms(c.getRentBasis(), c.getRentAmount(), c.getHoursIncluded(), c.getExtraHourRate(), c.getOperatorCharge(), c.getTransportCharge(),
                "OWNER".equals(c.getFuelBy()));
        for (RentalBill b : bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(c.getId())) {
            if (b.isDraft() || b.isFinalBill()) continue;
            boolean cut = t.monthly() ? t.metered() && b.getPeriodFrom().isAfter(returnDay) : b.getPeriodTo().isAfter(returnDay);
            if (cut) throw RentalService.conflict("The bill for " + b.getPeriodFrom() + " to " + b.getPeriodTo() + " is already final and has invoiced "
                    + (t.monthly() ? "the running hours up to its period, which a return on " + returnDay + " would charge again"
                                   : "days after " + returnDay)
                    + ". An administrator can reopen that bill and any after it first, then record the return on this date.");
        }
    }

    /** Dispatch and return values that a final bill was worked out from are frozen. */
    public void guardHandoverCorrection(RentalContract c, String kind) {
        List<RentalBill> all = bills.findByContractIdOrderByPeriodFromAscFinalBillAscIdAsc(c.getId());
        RentalHandover back = RentalHandover.RETURN.equals(kind) ? completed(c, RentalHandover.RETURN) : null;
        if (back != null && back.getCompletedAt() != null && all.stream().anyMatch(b -> !b.isDraft() && b.getFinalisedAt() != null && b.getFinalisedAt().isAfter(back.getCompletedAt())))
            throw RentalService.conflict("A bill finalised after the return was worked out from its date and hour meter: they can no longer be corrected. An administrator can reopen the bills finalised since the return first.");
        if (RentalHandover.DISPATCH.equals(kind) && c.getBilledUpTo() == null && all.stream().anyMatch(b -> !b.isDraft()))
            throw RentalService.conflict("A bill of this contract is already final: the dispatch date and hour meter can no longer be corrected. An administrator can reopen the bills first.");
        if (RentalHandover.RETURN.equals(kind) && all.stream().anyMatch(b -> !b.isDraft() && b.isFinalBill()))
            throw RentalService.conflict("The final bill of this contract is already final: the return date and hour meter can no longer be corrected. An administrator can reopen the bill first.");
    }

    // ------------------------------------------------------------------ lines typed by a person
    public View addLine(AuthUser me, Long billId, LineIn in) {
        RentalBill b = draft(me, billId);
        RentalBillLine l = new RentalBillLine();
        l.setBillId(b.getId()); l.setKind(RentalBillLine.OTHER); l.setPosition(1000);
        apply(l, in);
        lines.saveAndFlush(l);
        audit.log(me, AppModule.BILLING, "LINE", "RentalBill", b.getId(), "Added: " + l.getDescription() + ", Rs. " + l.getAmount().toPlainString());
        return view(b.getId(), me);
    }

    public View updateLine(AuthUser me, Long billId, Long lineId, LineIn in) {
        RentalBill b = draft(me, billId);
        RentalBillLine l = typed(b, lineId);
        apply(l, in);
        lines.saveAndFlush(l);
        audit.log(me, AppModule.BILLING, "LINE", "RentalBill", b.getId(), "Changed: " + l.getDescription() + ", Rs. " + l.getAmount().toPlainString());
        return view(b.getId(), me);
    }

    public View deleteLine(AuthUser me, Long billId, Long lineId) {
        RentalBill b = draft(me, billId);
        RentalBillLine l = typed(b, lineId);
        lines.delete(l);
        lines.flush();
        audit.log(me, AppModule.BILLING, "LINE", "RentalBill", b.getId(), "Removed: " + l.getDescription());
        return view(b.getId(), me);
    }

    private RentalBill draft(AuthUser me, Long billId) {
        RentalBill b = bills.findByIdAndTenantId(billId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bill not found"));
        lock(b.getContractId(), me.tenantId());
        em.refresh(b);
        if (!b.isDraft()) throw RentalService.conflict("This bill is finalised. Its lines can no longer change.");
        return b;
    }

    private RentalBillLine typed(RentalBill b, Long lineId) {
        RentalBillLine l = lines.findByIdAndBillId(lineId, b.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));
        if (!RentalBillLine.OTHER.equals(l.getKind())) throw RentalService.conflict("This line is calculated from the contract and the readings. It cannot be changed by hand.");
        return l;
    }

    private static void apply(RentalBillLine l, LineIn in) {
        String d = in.description() == null ? "" : in.description().trim();
        if (d.isEmpty()) throw bad("Description is required");
        if (d.length() > 255) throw bad("Description can have at most 255 characters");
        BigDecimal qty = in.qty() == null ? BigDecimal.ONE : in.qty();
        if (qty.signum() <= 0 || qty.stripTrailingZeros().scale() > 3 || qty.compareTo(new BigDecimal("1000000")) > 0)
            throw bad("Quantity must be more than zero, with at most three decimals");
        if (in.rate() == null || in.rate().signum() == 0 || in.rate().stripTrailingZeros().scale() > 2 || in.rate().abs().compareTo(new BigDecimal("100000000")) > 0)
            throw bad("Rate is required: not zero, with at most two decimals (a negative rate is a discount)");
        l.setDescription(d); l.setQty(qty); l.setUom(GensetController.trim(in.uom(), 20)); l.setRate(in.rate());
        l.setAmount(qty.multiply(in.rate()).setScale(2, RoundingMode.HALF_UP));
    }

    static String cut(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
