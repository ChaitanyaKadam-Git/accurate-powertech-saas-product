package com.saas.quote;

import static com.saas.quote.PdfKit.*;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.PageSize;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.saas.quote.CustomerStatementService.Line;
import com.saas.quote.CustomerStatementService.Statement;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The customer's statement of account on paper: every invoice, payment, credit and refund of the period, with a running balance. */
@Component
public class CustomerStatementRenderer {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final Map<String, String> KIND = Map.of("INVOICE", "Invoice", "PAYMENT", "Payment", "RENT_CREDIT", "Rent credit", "REFUND", "Refund");

    public byte[] render(String companyName, String companyAddress, Customer c, Statement s) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document d = new Document(PageSize.A4, 32, 32, 30, 30);
            PdfWriter.getInstance(d, out);
            d.open();

            PdfPTable head = table(2, 60, 40);
            PdfPCell left = plain(new Phrase(nz(companyName), popB(12, NAVY)));
            PdfPCell right = plain(new Phrase("STATEMENT OF ACCOUNT", mont(12, SKY)));
            right.setHorizontalAlignment(Element.ALIGN_RIGHT);
            head.addCell(left); head.addCell(right);
            d.add(head);
            if (!nz(companyAddress).isBlank()) d.add(para(companyAddress, body(8.5f, GREY), 11, 0));

            PdfPTable info = table(2, 60, 40);
            info.setSpacingBefore(10);
            PdfPCell who = plain(new Phrase(""));
            who.addElement(para(nz(c.getName()), bodyB(11, TEXT), 14, 1));
            if (!nz(c.getAddress()).isBlank()) who.addElement(para(c.getAddress(), body(9, TEXT), 12, 1));
            String ids = (nz(c.getCode()).isBlank() ? "" : "Customer " + c.getCode()) + (nz(c.getGstin()).isBlank() ? "" : (nz(c.getCode()).isBlank() ? "" : "   ") + "GSTIN " + c.getGstin());
            if (!ids.isBlank()) who.addElement(para(ids, body(9, GREY), 12, 0));
            PdfPCell range = plain(new Phrase(""));
            range.addElement(right(para("Period", bodyB(9, GREY), 12, 1)));
            range.addElement(right(para(DAY.format(s.from()) + " to " + DAY.format(s.to()), body(10, TEXT), 13, 0)));
            info.addCell(who); info.addCell(range);
            info.setSpacingAfter(10);
            d.add(info);

            PdfPTable t = table(7, 11, 13, 32, 11.5f, 11.5f, 9, 12);
            t.setHeaderRows(1);
            t.addCell(th("Date", Element.ALIGN_LEFT));
            t.addCell(th("Reference", Element.ALIGN_LEFT));
            t.addCell(th("Particulars", Element.ALIGN_LEFT));
            t.addCell(th("Debit", Element.ALIGN_RIGHT));
            t.addCell(th("Credit", Element.ALIGN_RIGHT));
            t.addCell(th("TDS", Element.ALIGN_RIGHT));
            t.addCell(th("Balance", Element.ALIGN_RIGHT));
            row(t, false, "", "", "Opening balance", null, null, null, s.opening(), true);
            int n = 0;
            for (Line l : s.rows()) {
                String what = KIND.getOrDefault(l.kind(), l.kind());
                String text = nz(l.description()).isBlank() || nz(l.description()).toLowerCase(Locale.ENGLISH).startsWith(what.toLowerCase(Locale.ENGLISH)) ? nz(l.description()) : what + ": " + l.description();
                row(t, n++ % 2 == 0, DAY.format(l.date()), nz(l.ref()), text.isBlank() ? what : text, l.debit(), l.credit(), l.tds(), l.balance(), false);
            }
            row(t, false, "", "", "Closing balance", null, null, null, s.closing(), true);
            d.add(t);

            PdfPTable foot = table(2, 60, 40);
            foot.setSpacingBefore(10);
            foot.addCell(plain(new Phrase(s.closing().signum() < 0 ? "The closing balance is in the customer's favour." : "", bodyI(9, GREY))));
            PdfPCell sums = plain(new Phrase(""));
            sums.addElement(right(para((s.closing().signum() < 0 ? "Amount in credit: " : "Amount due: ") + rupees(s.closing().abs()), bodyB(10.5f, NAVY), 14, 2)));
            sums.addElement(right(para("Deposit held (not part of the balance): " + rupees(s.depositHeld()), body(9, TEXT), 12, 0)));
            foot.addCell(sums);
            d.add(foot);
            d.add(para("TDS is the tax deducted at source by the customer and counts as settled. Rent credits are confirmed by a credit note from accounts.",
                    bodyI(8, GREY), 10.5f, 0));
            d.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not draw the customer statement", e);
        }
    }

    private static com.lowagie.text.Paragraph right(com.lowagie.text.Paragraph p) { p.setAlignment(Element.ALIGN_RIGHT); return p; }

    private static void row(PdfPTable t, boolean zebra, String date, String ref, String text, BigDecimal debit, BigDecimal credit, BigDecimal tds, BigDecimal balance, boolean strong) {
        t.addCell(td(new Phrase(date, body(8.5f, TEXT)), Element.ALIGN_LEFT, zebra));
        t.addCell(td(new Phrase(ref, body(8.5f, TEXT)), Element.ALIGN_LEFT, zebra));
        t.addCell(td(new Phrase(text, strong ? bodyB(9, TEXT) : body(8.5f, TEXT)), Element.ALIGN_LEFT, zebra));
        t.addCell(td(new Phrase(debit == null ? "" : inr(debit), body(8.5f, TEXT)), Element.ALIGN_RIGHT, zebra));
        t.addCell(td(new Phrase(credit == null ? "" : inr(credit), body(8.5f, TEXT)), Element.ALIGN_RIGHT, zebra));
        t.addCell(td(new Phrase(tds == null ? "" : inr(tds), body(8.5f, TEXT)), Element.ALIGN_RIGHT, zebra));
        t.addCell(td(new Phrase(balance == null ? "" : (balance.signum() < 0 ? inr(balance.abs()) + " Cr" : inr(balance)), strong ? bodyB(9, TEXT) : body(8.5f, TEXT)), Element.ALIGN_RIGHT, zebra));
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
