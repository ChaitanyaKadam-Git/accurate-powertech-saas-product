package com.saas.quote;

import static com.saas.quote.PdfKit.*;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.PageSize;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.io.ByteArrayOutputStream;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The one-page dispatch / return sheet: what went out or came back, in what condition, and who received it. It is printed,
 * signed at the site and its photo is added to the handover.
 */
@Component
public class HandoverSheetRenderer {
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm");

    public byte[] render(String companyName, RentalContract c, Customer customer, GensetUnit g, RentalHandover h, List<HandoverChecklist.Line> lines) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document d = new Document(PageSize.A4, 36, 36, 30, 28);
            PdfWriter.getInstance(d, out);
            d.open();
            boolean dispatch = RentalHandover.DISPATCH.equals(h.getKind());

            PdfPTable head = table(2, 60, 40);
            PdfPCell left = plain(new Phrase(nz(companyName), popB(12, NAVY)));
            PdfPCell right = plain(new Phrase("GENSET " + (dispatch ? "DISPATCH" : "RETURN") + " SHEET", mont(12, SKY)));
            right.setHorizontalAlignment(Element.ALIGN_RIGHT);
            head.addCell(left); head.addCell(right);
            head.setSpacingAfter(8);
            d.add(head);

            PdfPTable info = table(4, 19, 31, 19, 31);
            pair(info, "Contract", nz(c.getRefNo()));
            pair(info, dispatch ? "Dispatched on" : "Returned on", h.getAt() == null ? "" : h.getAt().format(WHEN));
            pair(info, "Customer", customer == null ? "" : nz(customer.getName()));
            pair(info, "Site contact", join(c.getSiteContact(), c.getSitePhone()));
            pair(info, "Genset", g == null ? "" : join(g.getCode(), g.getKva() == null ? null : g.getKva().stripTrailingZeros().toPlainString() + " kVA"));
            pair(info, "Make and model", g == null ? "" : join(g.getMake(), g.getModel()));
            pair(info, "Serial number", g == null ? "" : nz(g.getSerialNo()));
            pair(info, "Vehicle / challan", join(h.getVehicleNo(), h.getChallanNo()));
            pair(info, "Hour meter", h.getHourMeter() == null ? "" : h.getHourMeter().stripTrailingZeros().toPlainString() + " hours");
            pair(info, "Fuel level", h.getFuelPercent() == null ? "" : h.getFuelPercent() + "%");
            PdfPCell k = td(new Phrase("Site", bodyB(9, GREY)), Element.ALIGN_LEFT, false);
            PdfPCell v = td(new Phrase(nz(c.getSiteAddress()), body(9.5f, TEXT)), Element.ALIGN_LEFT, false);
            v.setColspan(3);
            info.addCell(k); info.addCell(v);
            info.setSpacingAfter(10);
            d.add(info);

            PdfPTable t = table(4, 6, 34, 14, 46);
            t.addCell(th("#", Element.ALIGN_CENTER));
            t.addCell(th("Condition check", Element.ALIGN_LEFT));
            t.addCell(th("Status", Element.ALIGN_CENTER));
            t.addCell(th("Remark", Element.ALIGN_LEFT));
            int n = 0;
            for (HandoverChecklist.Line l : lines) {
                boolean z = n % 2 == 1;
                t.addCell(td(new Phrase(String.valueOf(++n), body(9, GREY)), Element.ALIGN_CENTER, z));
                t.addCell(td(new Phrase(l.item(), body(9.5f, TEXT)), Element.ALIGN_LEFT, z));
                t.addCell(td(new Phrase(l.ok() == null ? "Not checked" : l.ok() ? "OK" : "Not OK", bodyB(9, l.ok() != null && !l.ok() ? NAVY : GREEN)), Element.ALIGN_CENTER, z));
                t.addCell(td(new Phrase(nz(l.remark()), body(9, TEXT)), Element.ALIGN_LEFT, z));
            }
            t.setSpacingAfter(8);
            d.add(t);

            if (h.getNotes() != null && !h.getNotes().isBlank()) d.add(para("Notes: " + h.getNotes(), body(9.5f, TEXT), 12.5f, 8));

            PdfPTable sign = table(2, 50, 50);
            sign.setSpacingBefore(6);
            sign.addCell(box((dispatch ? "Received by" : "Returned by") + " (customer)", join(h.getReceivedBy(), h.getReceivedPhone())));
            sign.addCell(box("For " + nz(companyName), nz(h.getUserName())));
            d.add(sign);
            d.add(para(dispatch ? "The genset named above was received at site in the condition recorded on this sheet."
                    : "The genset named above was taken back from site in the condition recorded on this sheet.", bodyI(8.5f, GREY), 11, 0));
            d.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not draw the handover sheet", e);
        }
    }

    private static void pair(PdfPTable t, String key, String value) {
        t.addCell(td(new Phrase(key, bodyB(9, GREY)), Element.ALIGN_LEFT, false));
        t.addCell(td(new Phrase(value, body(9.5f, TEXT)), Element.ALIGN_LEFT, false));
    }

    private static PdfPCell box(String title, String name) {
        PdfPCell c = new PdfPCell();
        c.setBorderColor(LINE);
        c.setPadding(8);
        c.setFixedHeight(92);
        c.addElement(para(title, bodyB(9, GREY), 11, 2));
        c.addElement(para(name.isBlank() ? "\u00a0" : name, body(10, TEXT), 12, 34));
        c.addElement(para("Signature and date", body(8.5f, GREY), 10, 0));
        return c;
    }

    private static String nz(String s) { return s == null ? "" : s; }
    private static String join(String a, String b) {
        return (nz(a).isBlank() ? "" : a.trim()) + (nz(a).isBlank() || nz(b).isBlank() ? "" : ", ") + (nz(b).isBlank() ? "" : b.trim());
    }
}
