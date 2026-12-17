package com.saas.quote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.saas.quote.RentBillCalculator.Credit;
import com.saas.quote.RentBillCalculator.Fill;
import com.saas.quote.RentBillCalculator.Line;
import com.saas.quote.RentBillCalculator.Period;
import com.saas.quote.RentBillCalculator.Terms;
import com.saas.quote.RentBillCalculator.Usage;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The billing rules on the worked examples of the design document. */
class RentBillCalculatorTest {
    private static BigDecimal bd(String v) { return new BigDecimal(v); }
    private static LocalDate d(int y, int m, int day) { return LocalDate.of(y, m, day); }
    private static Period p(LocalDate from, LocalDate to) { return new Period(from, to); }
    private static MeterPoint site(long id, LocalDate day, String meter) { return new MeterPoint(id, day.atTime(10, 0), bd(meter), true, false, null); }
    private static MeterPoint handover(LocalDate day, String meter) { return new MeterPoint(null, day.atTime(9, 0), bd(meter), false, false, null); }
    private static Line only(List<Line> lines, String kind) {
        List<Line> m = lines.stream().filter(l -> l.kind().equals(kind)).toList();
        assertEquals(1, m.size(), kind + " lines in " + lines);
        return m.get(0);
    }

    private static final Terms MONTHLY = new Terms("MONTH", bd("85000"), bd("300"), bd("250"), null, bd("12000"), false);
    private static final Terms DAILY = new Terms("DAY", bd("3000"), bd("8"), bd("250"), bd("500"), null, false);
    private static final Period DEC = p(d(2026, 12, 16), d(2026, 12, 31)), JAN = p(d(2027, 1, 1), d(2027, 1, 31)), FEB = p(d(2027, 2, 1), d(2027, 2, 28));

    @Test void partMonthRentIsDaysOverDaysInMonth() {
        assertEquals(bd("43870.97"), RentBillCalculator.share(bd("85000"), DEC));
        assertEquals(bd("85000.00"), RentBillCalculator.share(bd("85000"), JAN));
        assertEquals(bd("30357.14"), RentBillCalculator.share(bd("85000"), p(d(2027, 2, 1), d(2027, 2, 10))));
    }

    @Test void periodsRunFromDispatchToMonthEndThenCalendarMonths() {
        assertEquals(List.of(DEC, JAN, p(d(2027, 2, 1), d(2027, 2, 10))), RentBillCalculator.periods(d(2026, 12, 16), d(2027, 2, 10)));
        assertEquals(List.of(p(d(2026, 12, 16), d(2026, 12, 20))), RentBillCalculator.periods(d(2026, 12, 16), d(2026, 12, 20)));
        assertEquals(p(d(2026, 12, 31), d(2026, 12, 31)), RentBillCalculator.periods(d(2026, 12, 31), d(2027, 1, 15)).get(0));
        assertEquals(p(d(2027, 2, 1), d(2027, 2, 1)), RentBillCalculator.periods(d(2026, 12, 16), d(2027, 2, 1)).get(2));
        assertTrue(RentBillCalculator.periods(d(2027, 2, 2), d(2027, 2, 1)).isEmpty());
    }

    @Test void includedHoursFollowTheDays() {
        assertEquals(bd("154.8"), RentBillCalculator.includedHours(MONTHLY, DEC));
        assertEquals(bd("300.0"), RentBillCalculator.includedHours(MONTHLY, JAN));
        assertEquals(bd("80.0"), RentBillCalculator.includedHours(DAILY, p(d(2027, 1, 1), d(2027, 1, 10))));
        assertNull(RentBillCalculator.includedHours(new Terms("MONTH", bd("85000"), null, bd("250"), null, null, false), DEC));
    }

    @Test void closingReadingIsTheNearestWithinFiveDaysLaterOnATie() {
        MeterPoint out = handover(d(2026, 12, 16), "1600");
        MeterPoint a = site(1, d(2026, 12, 28), "1750"), b = site(2, d(2027, 1, 2), "1790"), c = site(3, d(2026, 12, 29), "1760");
        assertEquals(b, RentBillCalculator.closingReading(List.of(out, a, b), d(2026, 12, 31)).orElseThrow());
        assertEquals(b, RentBillCalculator.closingReading(List.of(out, c, b), d(2026, 12, 31)).orElseThrow());
        assertEquals(a, RentBillCalculator.closingReading(List.of(out, a, site(4, d(2027, 1, 4), "1800")), d(2026, 12, 31)).orElseThrow());
        assertTrue(RentBillCalculator.closingReading(List.of(out, site(5, d(2026, 12, 20), "1650")), d(2026, 12, 31)).isEmpty());
        assertTrue(RentBillCalculator.closingReading(List.of(site(6, d(2027, 1, 6), "1650")), d(2026, 12, 31)).isEmpty());
    }

    @Test void theOpeningPointIsNeverAClosingReadingButTheReturnCanBe() {
        MeterPoint out = handover(d(2026, 12, 30), "1600");
        assertTrue(RentBillCalculator.closingReading(List.of(out), d(2026, 12, 31)).isEmpty());
        MeterPoint back = handover(d(2027, 1, 2), "1650");
        assertEquals(back, RentBillCalculator.closingReading(List.of(out, back), d(2026, 12, 31)).orElseThrow());
    }

    @Test void lateReadingIsTheFirstOneAfterTheWindow() {
        MeterPoint out = handover(d(2026, 12, 16), "1600");
        MeterPoint early = site(1, d(2026, 12, 20), "1650"), late = site(2, d(2027, 1, 9), "1900"), later = site(3, d(2027, 1, 20), "2000");
        assertEquals(late, RentBillCalculator.lateReading(List.of(out, early, late, later), d(2026, 12, 31)).orElseThrow());
        assertTrue(RentBillCalculator.lateReading(List.of(out, early), d(2026, 12, 31)).isEmpty());
    }

    @Test void extraHoursAreRunMinusIncludedAtTheContractRate() {
        MeterPoint out = handover(d(2026, 12, 16), "1600.0"), end = site(1, d(2026, 12, 31), "1790.0");
        Usage u = RentBillCalculator.usage(MONTHLY, DEC, List.of(out, end), out, end);
        assertEquals(bd("190.0"), u.hoursRun());
        assertEquals(bd("154.8"), u.hoursIncluded());
        assertEquals(bd("35.2"), u.extraHours());
        Line l = only(RentBillCalculator.lines(MONTHLY, null, false, u, List.of(), "DG-001 125 kVA", "RNT/2026/1"), "EXTRA_HOURS");
        assertEquals(bd("8800.00"), l.amount());
        assertEquals(0, bd("35.2").compareTo(l.qty()));
        assertEquals(0, bd("250").compareTo(l.rate()));
        assertTrue(l.description().contains("190.0") && l.description().contains("154.8"), l.description());
    }

    @Test void noExtraHoursLineWhenRunIsWithinTheIncludedHours() {
        MeterPoint out = handover(d(2026, 12, 16), "1600"), end = site(1, d(2026, 12, 31), "1700");
        Usage u = RentBillCalculator.usage(MONTHLY, DEC, List.of(out, end), out, end);
        assertEquals(0, u.extraHours().signum());
        assertTrue(RentBillCalculator.lines(MONTHLY, null, false, u, List.of(), "DG-001", "RNT/2026/1").isEmpty());
    }

    @Test void extraHoursThatDoNotMultiplyToPaiseBecomeOneLineWithTheWorking() {
        Terms t = new Terms("MONTH", bd("85000"), bd("300"), bd("250.55"), null, null, false);
        MeterPoint out = handover(d(2027, 1, 1), "1000"), end = site(1, d(2027, 1, 31), "1335.3");
        Line l = only(RentBillCalculator.lines(t, null, false, RentBillCalculator.usage(t, JAN, List.of(out, end), out, end), List.of(), "DG-001", "R"), "EXTRA_HOURS");
        assertEquals(bd("8844.42"), l.amount());
        assertEquals(0, BigDecimal.ONE.compareTo(l.qty()));
        assertTrue(l.description().contains("35.3 h at 250.55"), l.description());
    }

    @Test void hoursAcrossAMeterReplacementAddBothMeters() {
        MeterPoint a = site(1, d(2027, 1, 2), "1790.0");
        MeterPoint change = new MeterPoint(2L, d(2027, 1, 10).atTime(10, 0), bd("5.0"), true, true, bd("1800.0"));
        MeterPoint end = site(3, d(2027, 1, 30), "45.0");
        assertEquals(bd("50.0"), RentBillCalculator.hoursBetween(List.of(handover(d(2026, 12, 16), "1600"), a, change, end), a, end));
    }

    @Test void dieselIsOneLinePerFillExactOrWithItsWorking() {
        List<Line> lines = RentBillCalculator.lines(new Terms("MONTH", bd("85000"), null, null, null, null, true), null, false, null,
                List.of(new Fill(7L, d(2027, 1, 5), bd("45.25"), bd("92.37")), new Fill(8L, d(2027, 1, 9), bd("40"), bd("90"))), "DG-001", "R");
        assertEquals(2, lines.size());
        assertEquals(bd("4179.74"), lines.get(0).amount());
        assertEquals(0, BigDecimal.ONE.compareTo(lines.get(0).qty()));
        assertTrue(lines.get(0).description().contains("45.25 L at 92.37"), lines.get(0).description());
        assertEquals(7L, lines.get(0).fuelEntryId());
        assertEquals(0, bd("40").compareTo(lines.get(1).qty()));
        assertEquals(0, bd("90").compareTo(lines.get(1).rate()));
        assertEquals(bd("3600.00"), lines.get(1).amount());
    }

    @Test void advanceBillCarriesRentOperatorAndTransportOnce() {
        Terms t = new Terms("MONTH", bd("85000"), bd("300"), bd("250"), bd("15000"), bd("12000"), false);
        List<Line> first = RentBillCalculator.lines(t, DEC, true, null, List.of(), "DG-001 125 kVA", "RNT/2026/1");
        assertEquals(bd("43870.97"), only(first, "RENT").amount());
        assertEquals(bd("7741.94"), only(first, "OPERATOR").amount());
        assertEquals(bd("12000.00"), only(first, "TRANSPORT").amount());
        String desc = first.get(0).description();
        assertTrue(desc.contains("16-31 Dec 2026") && desc.contains("DG-001 125 kVA") && desc.contains("RNT/2026/1") && desc.contains("16 of 31 days"), desc);
        List<Line> second = RentBillCalculator.lines(t, JAN, false, null, List.of(), "DG-001 125 kVA", "RNT/2026/1");
        assertEquals(bd("85000.00"), only(second, "RENT").amount());
        assertEquals(0, bd("85000").compareTo(only(second, "RENT").rate()));
        assertEquals(bd("15000.00"), only(second, "OPERATOR").amount());
        assertTrue(second.stream().noneMatch(l -> l.kind().equals("TRANSPORT")));
        assertTrue(second.get(0).description().contains("1-31 Jan 2027"), second.get(0).description());
    }

    @Test void dayBasisChargesRatePerDay() {
        Period ten = p(d(2027, 1, 1), d(2027, 1, 10));
        List<Line> lines = RentBillCalculator.lines(DAILY, ten, false, null, List.of(), "DG-001", "R");
        assertEquals(bd("30000.00"), only(lines, "RENT").amount());
        assertEquals(0, bd("10").compareTo(only(lines, "RENT").qty()));
        assertEquals(bd("5000.00"), only(lines, "OPERATOR").amount());
        assertTrue(RentBillCalculator.credits(DAILY, d(2027, 1, 5), List.of(ten)).isEmpty());
    }

    @Test void earlyReturnCreditsTheUnusedDaysOfAnInvoicedMonth() {
        List<Credit> c = RentBillCalculator.credits(MONTHLY, d(2027, 2, 10), List.of(DEC, JAN, FEB));
        assertEquals(1, c.size());
        assertEquals(18, c.get(0).days());
        assertEquals(bd("54642.86"), c.get(0).net());
        assertEquals(p(d(2027, 2, 11), d(2027, 2, 28)), c.get(0).unused());
    }

    @Test void creditIsWhatWasInvoicedLessTheDaysUsedLineByLine() {
        Terms t = new Terms("MONTH", bd("85000"), null, null, bd("15000"), null, false);
        // invoiced 85,000.00 + 15,000.00; ten days used cost 30,357.14 + 5,357.14; the credit is the rest, so the three add up to the paisa
        assertEquals(bd("64285.72"), RentBillCalculator.credits(t, d(2027, 2, 10), List.of(FEB)).get(0).net());
        assertEquals(bd("30161.29"), RentBillCalculator.credits(MONTHLY, d(2026, 12, 20), List.of(DEC)).get(0).net());
    }

    @Test void noCreditWhenReturnedOnTheLastInvoicedDay() {
        assertTrue(RentBillCalculator.credits(MONTHLY, d(2027, 2, 28), List.of(JAN, FEB)).isEmpty());
    }

    @Test void aMonthInvoicedWhollyAfterTheReturnIsCreditedInFull() {
        Period mar = p(d(2027, 3, 1), d(2027, 3, 31));
        List<Credit> c = RentBillCalculator.credits(MONTHLY, d(2027, 2, 10), List.of(FEB, mar));
        assertEquals(2, c.size());
        assertEquals(31, c.get(1).days());
        assertEquals(bd("85000.00"), c.get(1).net());
        assertEquals(mar, c.get(1).unused());
    }

    @Test void contractWithoutExtraHourTermsIsNotMetered() {
        assertTrue(MONTHLY.metered());
        assertFalse(new Terms("MONTH", bd("85000"), bd("300"), null, null, null, false).metered());
        assertFalse(new Terms("MONTH", bd("85000"), null, bd("250"), null, null, false).metered());
    }
}
