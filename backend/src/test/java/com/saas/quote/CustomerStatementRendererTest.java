package com.saas.quote;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.saas.quote.CustomerStatementService.Line;
import com.saas.quote.CustomerStatementService.Statement;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The printable customer statement. Also written to target/sample-customer-statement.pdf to check by eye. */
class CustomerStatementRendererTest {
    private static BigDecimal bd(String v) { return new BigDecimal(v); }

    @Test void statementListsInvoicesPaymentsCreditsAndTheClosingBalance() throws Exception {
        Customer c = new Customer();
        c.setName("Metro Hospital"); c.setCode("CUST-0007"); c.setAddress("Kothrud, Pune 411038"); c.setGstin("27ABCDE1234F1Z5");
        List<Line> rows = List.of(
                new Line(LocalDate.of(2026, 12, 16), "INVOICE", "INV/2026/41", "Rent, contract RNT/2026/7, 16-31 Dec 2026", bd("65927.74"), null, null, bd("75927.74")),
                new Line(LocalDate.of(2026, 12, 20), "PAYMENT", "INV/2026/41", "NEFT UTR 4455", null, bd("64608.19"), bd("1319.55"), bd("10000.00")),
                new Line(LocalDate.of(2027, 2, 1), "INVOICE", "INV/2027/3", "Rent, contract RNT/2026/7, 1-28 Feb 2027", bd("100300.00"), null, null, bd("110300.00")),
                new Line(LocalDate.of(2027, 2, 3), "PAYMENT", "INV/2027/3", "Cheque 000123", null, bd("100300.00"), null, bd("10000.00")),
                new Line(LocalDate.of(2027, 2, 10), "RENT_CREDIT", "INV/2027/3", "Rent credit, early return (18 days, 11-28 Feb 2027). Credit note to be issued by accounts.", null, bd("64478.57"), null, bd("-54478.57")),
                new Line(LocalDate.of(2027, 2, 14), "REFUND", "INV/2027/3", "NEFT UTR 9001", bd("54478.57"), null, null, bd("0.00")));
        Statement s = new Statement(7L, "Metro Hospital", LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31), bd("10000.00"), rows, bd("0.00"), bd("100000.00"));

        byte[] pdf = new CustomerStatementRenderer().render("Accurate Powertech India Pvt Ltd", "Plot 12, MIDC Bhosari, Pune 411026", c, s);
        Files.write(Path.of("target", "sample-customer-statement.pdf"), pdf);

        PdfReader reader = new PdfReader(pdf);
        StringBuilder all = new StringBuilder();
        for (int p = 1; p <= reader.getNumberOfPages(); p++) all.append(new PdfTextExtractor(reader).getTextFromPage(p)).append(' ');
        String text = all.toString().replaceAll("\\s+", " ");
        for (String expected : List.of("Metro Hospital", "CUST-0007", "INV/2026/41", "INV/2027/3", "Opening balance", "10,000.00", "65,927.74", "1,319.55",
                "Rent credit", "64,478.57", "Refund", "54,478.57", "Closing balance", "Deposit held", PdfKit.inr(bd("100000.00")), "Credit note to be issued by accounts"))
            assertTrue(text.contains(expected), "statement should show \"" + expected + "\" in: " + text);
    }
}
