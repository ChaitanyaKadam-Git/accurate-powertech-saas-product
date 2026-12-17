package com.saas.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The rent billing rules as plain functions of dates, contract terms and meter values. Nothing here reads the database or the
 * clock, so every rule can be checked on a worked example.
 *
 * Month basis: rent and operator are charged ahead for the period, running hours and diesel behind for the period before.
 * Day basis: everything is charged behind, for the period itself. A period never crosses a calendar month.
 * Money is rounded to paise and hours to one decimal, half up.
 */
public final class RentBillCalculator {
    private RentBillCalculator() {}

    /** Days around a period's last day in which a site reading counts as its closing reading. */
    public static final int READING_WINDOW_DAYS = 5;
    private static final DateTimeFormatter MONTH_YEAR = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    public record Terms(String rentBasis, BigDecimal rentAmount, BigDecimal hoursIncluded, BigDecimal extraHourRate, BigDecimal operatorCharge,
                        BigDecimal transportCharge, boolean ownerFuel) {
        public boolean monthly() { return !"DAY".equals(rentBasis); }
        /** Running hours are charged only when the contract gives both the hours included and a rate for the hours beyond. */
        public boolean metered() { return hoursIncluded != null && extraHourRate != null && extraHourRate.signum() > 0; }
    }

    public record Period(LocalDate from, LocalDate to) {
        public int days() { return (int) ChronoUnit.DAYS.between(from, to) + 1; }
        public int daysInMonth() { return from.lengthOfMonth(); }
        public boolean fullMonth() { return from.getDayOfMonth() == 1 && to.equals(from.withDayOfMonth(from.lengthOfMonth())); }
        public boolean contains(LocalDate d) { return !d.isBefore(from) && !d.isAfter(to); }
        /** "16-31 Dec 2026", or "1 Feb 2027" for a single day. */
        public String label() {
            return (from.equals(to) ? "" + from.getDayOfMonth() : from.getDayOfMonth() + "-" + to.getDayOfMonth()) + " " + MONTH_YEAR.format(from);
        }
    }

    public record Fill(Long id, LocalDate date, BigDecimal litres, BigDecimal rate) {}
    public record Line(String kind, String description, BigDecimal qty, String uom, BigDecimal rate, BigDecimal amount, Long fuelEntryId) {}
    public record Usage(Period period, BigDecimal openingMeter, BigDecimal closingMeter, BigDecimal hoursRun, BigDecimal hoursIncluded, BigDecimal extraHours) {}
    /** Rent to give back for days of an invoiced period that fall after the return. net is before GST. */
    public record Credit(Period unused, int days, BigDecimal net) {}

    // ------------------------------------------------------------------ periods and shares
    /** From the first billed day to its month end, then whole calendar months, the last one cut at {@code through}. */
    public static List<Period> periods(LocalDate billingStart, LocalDate through) {
        List<Period> out = new ArrayList<>();
        LocalDate from = billingStart;
        while (!from.isAfter(through)) {
            LocalDate monthEnd = from.withDayOfMonth(from.lengthOfMonth());
            out.add(new Period(from, monthEnd.isAfter(through) ? through : monthEnd));
            from = monthEnd.plusDays(1);
        }
        return out;
    }

    /** A monthly amount for the period: all of it for a whole calendar month, else days over the days of that month. */
    public static BigDecimal share(BigDecimal monthly, Period p) {
        if (p.fullMonth()) return money(monthly);
        return monthly.multiply(BigDecimal.valueOf(p.days())).divide(BigDecimal.valueOf(p.daysInMonth()), 2, RoundingMode.HALF_UP);
    }

    /** Hours the rent covers in the period; null when the contract sets none. */
    public static BigDecimal includedHours(Terms t, Period p) {
        if (t.hoursIncluded() == null) return null;
        BigDecimal days = BigDecimal.valueOf(p.days());
        if (!t.monthly()) return t.hoursIncluded().multiply(days).setScale(1, RoundingMode.HALF_UP);
        if (p.fullMonth()) return t.hoursIncluded().setScale(1, RoundingMode.HALF_UP);
        return t.hoursIncluded().multiply(days).divide(BigDecimal.valueOf(p.daysInMonth()), 1, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ meter
    /**
     * The reading that closes a period: the one nearest to its last day, at most five days before or after, the later one on
     * a tie. The first point of the timeline is where counting starts and never closes anything.
     */
    public static Optional<MeterPoint> closingReading(List<MeterPoint> timeline, LocalDate periodEnd) {
        MeterPoint best = null;
        long bestGap = Long.MAX_VALUE;
        for (int i = 1; i < timeline.size(); i++) {
            MeterPoint p = timeline.get(i);
            long gap = Math.abs(ChronoUnit.DAYS.between(periodEnd, p.at().toLocalDate()));
            if (gap <= READING_WINDOW_DAYS && gap <= bestGap) { best = p; bestGap = gap; }
        }
        return Optional.ofNullable(best);
    }

    /** The first reading taken after the window of a period has passed: what an administrator may close the period with. */
    public static Optional<MeterPoint> lateReading(List<MeterPoint> timeline, LocalDate periodEnd) {
        for (int i = 1; i < timeline.size(); i++)
            if (timeline.get(i).at().toLocalDate().isAfter(periodEnd.plusDays(READING_WINDOW_DAYS))) return Optional.of(timeline.get(i));
        return Optional.empty();
    }

    /** Hours run between two points of the timeline, adding both meters across a replacement. */
    public static BigDecimal hoursBetween(List<MeterPoint> timeline, MeterPoint opening, MeterPoint closing) {
        int from = timeline.indexOf(opening), to = timeline.lastIndexOf(closing);
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = from + 1; from >= 0 && i <= to; i++) sum = sum.add(timeline.get(i).hoursSince(timeline.get(i - 1)));
        return sum.max(BigDecimal.ZERO).setScale(1, RoundingMode.HALF_UP);
    }

    public static Usage usage(Terms t, Period p, List<MeterPoint> timeline, MeterPoint opening, MeterPoint closing) {
        BigDecimal run = hoursBetween(timeline, opening, closing);
        BigDecimal included = includedHours(t, p);
        BigDecimal extra = !t.metered() ? null : run.subtract(included).max(BigDecimal.ZERO).setScale(1, RoundingMode.HALF_UP);
        return new Usage(p, opening.meter(), closing.meter(), run, included, extra);
    }

    // ------------------------------------------------------------------ lines
    /**
     * The calculated lines of one bill. rentPeriod is the period rent is charged for (none on the final bill of a month-basis
     * contract); usage carries the running hours of the period charged behind (none on a first bill or while its closing
     * reading is missing); fills are the diesel fills to charge. The first line names the genset and the contract.
     */
    public static List<Line> lines(Terms t, Period rentPeriod, boolean chargeTransport, Usage usage, List<Fill> fills, String gensetLabel, String contractRef) {
        List<Line> out = new ArrayList<>();
        if (rentPeriod != null) {
            out.add(periodLine(RentalBillLine.RENT, "Rent", t, t.rentAmount(), rentPeriod));
            if (t.operatorCharge() != null && t.operatorCharge().signum() > 0)
                out.add(periodLine(RentalBillLine.OPERATOR, "Operator charge", t, t.operatorCharge(), rentPeriod));
            if (chargeTransport && t.transportCharge() != null && t.transportCharge().signum() > 0)
                out.add(new Line(RentalBillLine.TRANSPORT, "Transport charge", BigDecimal.ONE, "trip", money(t.transportCharge()), money(t.transportCharge()), null));
        }
        if (usage != null && usage.extraHours() != null && usage.extraHours().signum() > 0) {
            String what = "Extra running hours, " + usage.period().label() + ": " + usage.hoursRun().toPlainString() + " h run, "
                    + usage.hoursIncluded().toPlainString() + " h included";
            out.add(product(RentalBillLine.EXTRA_HOURS, what, usage.extraHours(), "hour", t.extraHourRate(),
                    usage.extraHours().toPlainString() + " h at " + plain(t.extraHourRate()), null));
        }
        for (Fill f : fills)
            out.add(product(RentalBillLine.DIESEL, "Diesel filled on " + f.date().getDayOfMonth() + " " + MONTH_YEAR.format(f.date()), f.litres(), "L", f.rate(),
                    plain(f.litres()) + " L at " + plain(f.rate()), f.id()));
        if (!out.isEmpty()) {
            Line first = out.get(0);
            out.set(0, new Line(first.kind(), first.description() + ", " + gensetLabel + ", contract " + contractRef, first.qty(), first.uom(), first.rate(),
                    first.amount(), first.fuelEntryId()));
        }
        return out;
    }

    /** Rent or operator charge for a period: per day on a day-basis contract, else the month or its share. */
    private static Line periodLine(String kind, String what, Terms t, BigDecimal rate, Period p) {
        String text = what + " for " + p.label();
        if (!t.monthly()) return new Line(kind, text, BigDecimal.valueOf(p.days()), "day", money(rate), money(rate.multiply(BigDecimal.valueOf(p.days()))), null);
        if (p.fullMonth()) return new Line(kind, text, BigDecimal.ONE, "month", money(rate), money(rate), null);
        BigDecimal amount = share(rate, p);
        return new Line(kind, text + " (" + p.days() + " of " + p.daysInMonth() + " days at " + plain(rate) + " per month)", BigDecimal.ONE, "lot", amount, amount, null);
    }

    /** qty x rate when that is exact to the paisa; else one line of the rounded amount with the working in its description. */
    private static Line product(String kind, String what, BigDecimal qty, String uom, BigDecimal rate, String working, Long fuelEntryId) {
        BigDecimal exact = qty.multiply(rate);
        BigDecimal amount = money(exact);
        if (exact.compareTo(amount) == 0) return new Line(kind, what, qty, uom, money(rate), amount, fuelEntryId);
        return new Line(kind, what + ": " + working, BigDecimal.ONE, "lot", amount, amount, fuelEntryId);
    }

    // ------------------------------------------------------------------ early return
    /**
     * Month basis only. For every invoiced rent period that reaches past the return day: what was invoiced less what the days
     * actually used cost, rent and operator charge each on its own, so invoice, used days and credit always add up.
     */
    public static List<Credit> credits(Terms t, LocalDate returnDate, List<Period> invoicedRentPeriods) {
        List<Credit> out = new ArrayList<>();
        if (!t.monthly()) return out;
        for (Period p : invoicedRentPeriods) {
            if (!p.to().isAfter(returnDate)) continue;
            Period used = p.from().isAfter(returnDate) ? null : new Period(p.from(), returnDate);
            Period unused = new Period(used == null ? p.from() : returnDate.plusDays(1), p.to());
            BigDecimal net = unusedShare(t.rentAmount(), p, used).add(unusedShare(t.operatorCharge(), p, used));
            if (net.signum() > 0) out.add(new Credit(unused, unused.days(), net));
        }
        return out;
    }

    private static BigDecimal unusedShare(BigDecimal monthly, Period invoiced, Period used) {
        if (monthly == null || monthly.signum() <= 0) return BigDecimal.ZERO.setScale(2);
        return share(monthly, invoiced).subtract(used == null ? BigDecimal.ZERO : share(monthly, used));
    }

    static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }
    private static String plain(BigDecimal v) { return v.stripTrailingZeros().scale() < 0 ? v.setScale(0).toPlainString() : v.stripTrailingZeros().toPlainString(); }
}
