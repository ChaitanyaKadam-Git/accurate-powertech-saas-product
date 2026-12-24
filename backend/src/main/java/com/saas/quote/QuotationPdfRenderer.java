package com.saas.quote;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfGState;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPCellEvent;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.saas.quote.PdfKit.*;

/**
 * Quotation PDF in the Accurate Powertech design: photo cover, contents, cover letter, lettered chapters, thank-you page.
 * <p>
 * Everything printed comes from the Quotation (client, items, GST, sections), the company record (name, address, logo,
 * cover photo, signatory) and the application settings (app.pdf.*). Nothing is typed into this class except layout and
 * the generic wording of the cover letter, which was already in the previous version of the PDF.
 * <p>
 * The document is rendered twice: pass 1 records the page each chapter starts on, pass 2 prints them in the contents page.
 */
@Component
public class QuotationPdfRenderer {
    private static final float LM = 51f;                                   // left / right page margin (18 mm)
    private static final float PAGE_W = PageSize.A4.getWidth(), PAGE_H = PageSize.A4.getHeight();
    private static final float CW = PAGE_W - 2 * LM;                       // content width
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy");
    private static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
    /** Share of the year's generation in each month for a typical Maharashtra site (sums to 100). */
    private static final double[] MONTH_SHARE = {9.4, 8.8, 10.0, 9.6, 9.4, 7.2, 6.2, 6.4, 7.6, 8.4, 8.0, 9.0};

    private final StorageService storage;

    @Value("${app.pdf.tagline:First in Trust}") private String tagline;
    @Value("${app.pdf.closing-line:Integrity, Consistency, and Long-term Vision}") private String closingLine;
    @Value("${app.pdf.thank-you-page:true}") private boolean thankYouPage;
    @Value("${app.pdf.generation.enabled:true}") private boolean generationEnabled;
    @Value("${app.pdf.generation.yield-kwh-per-kwp:1450}") private double yieldKwhPerKwp;
    @Value("${app.pdf.generation.emission-kg-per-kwh:0.71}") private double emissionKgPerKwh;
    @Value("${app.pdf.generation.tree-kg-co2-per-year:21}") private double treeKgPerYear;

    public QuotationPdfRenderer(StorageService storage) { this.storage = storage; }

    /** One lettered chapter: a section of the quotation, or the generated generation / impact page. */
    private record Chapter(String title, QuoteSection section, boolean generation) {}

    /** Where section content is written: straight into the document, or into a block that is kept together on one page. */
    @FunctionalInterface
    private interface Sink { void add(Element e) throws Exception; }

    // ---------------------------------------------------------------------------------------------------------------
    // entry point
    // ---------------------------------------------------------------------------------------------------------------

    /** draft: prints a "DRAFT" mark across every page, for a quotation that is not approved yet. */
    public byte[] build(Quotation q, AppUser u, boolean draft) {
        try {
            List<Chapter> chapters = chapters(q);
            Map<Integer, Integer> first = new HashMap<>();
            render(q, u, draft, chapters, null, first);                       // pass 1: find the chapter pages
            return render(q, u, draft, chapters, first, new HashMap<>());     // pass 2: print them
        } catch (Exception e) {
            throw new IllegalStateException("PDF generation failed", e);
        }
    }

    private List<Chapter> chapters(Quotation q) {
        List<QuoteSection> visible = new ArrayList<>();
        for (QuoteSection s : q.getSections()) {
            if (!s.isVisible()) continue;
            if ("TEXT".equals(s.getKind()) && blank(s.getContent()) && s.getImageKeys().isEmpty()) continue;
            visible.add(s);
        }
        visible.sort(Comparator.comparingInt(QuoteSection::getPosition));
        // price page: the Bill of Material first and the Commercial Offer directly below it, whatever the saved order
        int bomAt = indexOfKind(visible, "BOM"), offerAt = indexOfKind(visible, "OFFER");
        if (bomAt >= 0 && offerAt >= 0) {
            QuoteSection offer = visible.remove(offerAt);
            visible.add(indexOfKind(visible, "BOM") + 1, offer);
        }
        if (q.isRental()) rentalOrder(q, visible);
        boolean generation = generationEnabled && !genset(q) && q.getCapacityKw() != null && q.getCapacityKw().signum() > 0;
        List<Chapter> out = new ArrayList<>();
        boolean added = false;
        for (QuoteSection s : visible) {
            // the generation page sits before the bill / price pair so that the two stay together
            if (generation && !added && ("BOM".equals(s.getKind()) || "OFFER".equals(s.getKind()))) {
                out.add(new Chapter("Indicative Generation & Environmental Impact", null, true));
                added = true;
            }
            out.add(new Chapter(q.isRental() && "OFFER".equals(s.getKind()) ? "Rental terms" : q.isRental() && "BOM".equals(s.getKind()) ? "One-time charges"
                    : blank(s.getTitle()) ? "Section" : s.getTitle(), s, false));
        }
        return out;
    }

    /**
     * A rental offer: the price chapter becomes "Rental terms" (added when the template has none), the bill of material
     * becomes "One-time charges" directly below it, and is left out when there are no such charges.
     */
    private static void rentalOrder(Quotation q, List<QuoteSection> visible) {
        int bomAt = indexOfKind(visible, "BOM");
        QuoteSection bom = bomAt < 0 ? null : visible.remove(bomAt);
        int offerAt = indexOfKind(visible, "OFFER");
        if (offerAt < 0) {
            QuoteSection terms = new QuoteSection();
            terms.setKind("OFFER");
            terms.setPosition(Integer.MAX_VALUE);
            offerAt = bomAt >= 0 ? Math.min(bomAt, visible.size()) : visible.size();
            visible.add(offerAt, terms);
        }
        if (bom != null && !q.getItems().isEmpty()) visible.add(offerAt + 1, bom);
    }

    private static int indexOfKind(List<QuoteSection> list, String kind) {
        for (int i = 0; i < list.size(); i++) if (kind.equals(list.get(i).getKind())) return i;
        return -1;
    }

    private byte[] render(Quotation q, AppUser u, boolean draft, List<Chapter> chapters, Map<Integer, Integer> known, Map<Integer, Integer> collect) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document d = new Document(PageSize.A4, LM, LM, 84, 52);
        PdfWriter w = PdfWriter.getInstance(d, out);
        Decor decor = new Decor(u, q, loadImage(u.getLogoKey()), draft);
        w.setPageEvent(decor);
        d.open();

        if (q.isShowCover()) {
            decor.suppress = true;                       // the cover has its own artwork, no header / footer
            cover(w, q, u);
            w.setPageEmpty(false);
            d.newPage();
            decor.suppress = false;
        }

        toc(d, q, chapters, known);
        d.newPage();
        if (q.isShowLetter()) { letter(d, q, u); d.newPage(); }

        Sink doc = d::add;
        for (int i = 0; i < chapters.size(); i++) {
            Chapter ch = chapters.get(i);
            QuoteSection sec = ch.section();
            String kind = sec == null ? "" : sec.getKind();
            boolean bom = "BOM".equals(kind), offer = "OFFER".equals(kind);
            final int idx = i;
            Runnable startedOnThisPage = () -> collect.put(idx, w.getPageNumber());   // fires when the heading is really drawn
            boolean last = i == chapters.size() - 1;

            if (bom || offer || ch.generation()) {
                // chapters with their own page rules (bill + price page, generation page)
                if ((bom && !q.isRental()) || ch.generation() || (offer && q.isRental())) d.newPage();
                // the offer is never split: it needs about 330 pt, otherwise it moves whole to the next page
                else if (w.getVerticalPosition(true) - d.bottom() < 330) d.newPage();
                d.add(head(letter(i), ch.title(), false, startedOnThisPage));
                if (ch.generation()) generation(d, q);
                else if (bom) { bom(d, q); if (q.isRental()) chargesTotal(d, q); }
                else if (q.isRental()) rentalTerms(d, q);
                else offer(d, q);
                if (sec != null) images(doc, sec.getImageKeys(), sec.getImageColumns(), false);
                if ((q.isRental() ? bom || offer && !nextIsBom(chapters, i) : offer) && !last) d.newPage();   // the bill page is dedicated: the next chapter starts on a fresh page
                if (last) signOff(doc, q, u);
            } else {
                // text chapter: heading, text and photos are built as one block. If the block fits on a page it is never
                // split (it moves whole to the next page); only a block taller than a page is allowed to continue.
                List<Element> parts = new ArrayList<>();
                Sink block = parts::add;
                parts.add(head(letter(i), ch.title(), true, startedOnThisPage));
                parts.add(spacer(8));
                textSection(block, sec, q);
                if (last) signOff(block, q, u);
                keepTogether(d, parts);
            }
        }
        if (chapters.isEmpty()) signOff(doc, q, u);

        if (thankYouPage) {
            d.newPage();
            decor.suppress = true;
            thankYou(w, q, u);
            w.setPageEmpty(false);
        }
        d.close();
        return out.toByteArray();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // page furniture: header and footer on every inner page
    // ---------------------------------------------------------------------------------------------------------------

    private static final class Decor extends PdfPageEventHelper {
        boolean suppress;
        private final boolean draft;
        private final Image logo;
        private final String company, address, ref, tag;

        Decor(AppUser u, Quotation q, Image logo, boolean draft) {
            this.draft = draft;
            this.logo = logo;
            this.company = s(u.getCompanyName());
            this.address = s(u.getAddress());
            LocalDate date = q.getQuoteDate() == null ? LocalDate.now() : q.getQuoteDate();
            this.ref = (blank(q.getRefNo()) ? "" : "Ref: " + q.getRefNo() + "  |  ") + date.format(DATE);
            BusinessLine line = BusinessLine.of(q.getBusinessLine());
            String cap = q.getCapacityKw() == null ? "" : q.getCapacityKw().stripTrailingZeros().toPlainString() + " " + line.unit + " ";
            this.tag = (cap + (line == BusinessLine.GENSET ? "DIESEL GENERATOR SET" : "ROOFTOP SOLAR PV")).toUpperCase();
        }

        @Override
        public void onEndPage(PdfWriter w, Document d) {
            if (draft) draftMark(w);
            if (suppress) return;
            PdfContentByte cb = w.getDirectContent();
            cb.saveState();
            // colour band along the top
            cb.setColorFill(SKY); cb.rectangle(0, PAGE_H - 8.5f, PAGE_W, 8.5f); cb.fill();
            cb.setColorFill(GREEN); cb.rectangle(0, PAGE_H - 8.5f, 136, 8.5f); cb.fill();
            // logo (or the company name) top left
            if (logo != null) {
                logo.scaleToFit(110, 30);
                logo.setAbsolutePosition(LM, PAGE_H - 25 - logo.getScaledHeight());
                try { cb.addImage(logo); } catch (Exception ignored) { /* a bad logo must not break the PDF */ }
            } else {
                ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(company, mont(12, NAVY)), LM, PAGE_H - 44, 0);
            }
            ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase(ref, body(8, GREY)), PAGE_W - LM, PAGE_H - 38, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase(tag, popM(7.5f, GREEN)), PAGE_W - LM, PAGE_H - 51, 0);
            cb.setColorStroke(LINE); cb.setLineWidth(0.8f);
            cb.moveTo(LM, PAGE_H - 68); cb.lineTo(PAGE_W - LM, PAGE_H - 68); cb.stroke();
            // footer
            cb.moveTo(LM, 42); cb.lineTo(PAGE_W - LM, 42); cb.stroke();
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(company.toUpperCase(), popB(7, NAVY)), LM, 30.5f, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(address, body(7.5f, GREY)), LM, 19.5f, 0);
            cb.setColorFill(GREEN); cb.roundRectangle(PAGE_W - LM - 25.5f, 14.5f, 25.5f, 17.5f, 4.5f); cb.fill();
            ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(String.valueOf(w.getPageNumber()), bodyB(8.5f, WHITE)), PAGE_W - LM - 12.75f, 19.5f, 0);
            cb.restoreState();
        }

        private static void draftMark(PdfWriter w) {
            PdfContentByte cb = w.getDirectContent();
            PdfGState faint = new PdfGState();
            faint.setFillOpacity(0.18f);
            cb.saveState();
            cb.setGState(faint);
            ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase("DRAFT", popB(150, GREY)), PAGE_W / 2, PAGE_H / 2 - 50, 52);
            cb.restoreState();
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // cover and thank-you page (drawn on the page directly)
    // ---------------------------------------------------------------------------------------------------------------

    private void cover(PdfWriter w, Quotation q, AppUser u) throws Exception {
        PdfContentByte cb = w.getDirectContent();
        BusinessLine line = BusinessLine.of(q.getBusinessLine());
        boolean gen = line == BusinessLine.GENSET;
        LocalDate date = q.getQuoteDate() == null ? LocalDate.now() : q.getQuoteDate();

        // logo top left, reference and date top right
        Image logo = loadImage(u.getLogoKey());
        if (logo != null) {
            logo.scaleToFit(190, 60);
            logo.setAbsolutePosition(LM, PAGE_H - 37 - logo.getScaledHeight());
            cb.addImage(logo);
        } else {
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(s(u.getCompanyName()), mont(20, NAVY)), LM, PAGE_H - 62, 0);
        }
        if (!blank(q.getRefNo())) ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase("Ref: " + q.getRefNo(), body(9, GREY)), PAGE_W - LM, PAGE_H - 52, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase("Date: " + date.format(DATE), body(9, GREY)), PAGE_W - LM, PAGE_H - 66, 0);

        // headline
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(q.isRental() ? "GENSET RENTAL OFFER" : gen ? "SUPPLY & COMMISSIONING OFFER" : "TURNKEY EPC PROPOSAL", popB(9.5f, GREEN)), LM, PAGE_H - 168, 0);
        String title = !blank(q.getPdfTitle()) ? q.getPdfTitle().toUpperCase() : (gen ? "TECHNO-COMMERCIAL\nOFFER" : "TECHNO-COMMERCIAL\nPROPOSAL");
        ColumnText ct = new ColumnText(cb);
        ct.setSimpleColumn(LM, PAGE_H - 270, PAGE_W - LM, PAGE_H - 176);
        ct.setLeading(38);
        ct.addText(new Phrase(title, mont(31, NAVY)));
        ct.go();
        cb.setColorFill(SKY); cb.rectangle(LM, PAGE_H - 270, 62, 4.5f); cb.fill();
        cb.setColorFill(GREEN); cb.rectangle(LM + 62, PAGE_H - 270, 28, 4.5f); cb.fill();

        String subtitle = q.isRental() ? "Rental of " + rentalUnits(q) + kw(q) + " kVA Diesel Generator Set"
                : gen ? "Supply, Installation & Commissioning of " + kw(q) + " kVA Diesel Generator Set"
                : kw(q) + " kWp Grid-Connected Rooftop Solar PV Power Project";
        Phrase sub = new Phrase();
        sub.add(new Chunk(subtitle, popB(13, NAVY)));
        if (!blank(q.getProjectLocation())) { sub.add(new Chunk("\n")); sub.add(new Chunk(q.getProjectLocation(), body(12, GREY))); }
        ColumnText ct2 = new ColumnText(cb);
        ct2.setSimpleColumn(LM, PAGE_H - 342, PAGE_W - LM, PAGE_H - 280);
        ct2.setLeading(18);
        ct2.addText(sub);
        ct2.go();

        // photo band: the quotation's cover image, else the company's, else the bundled default, else a plain sky gradient
        float y1 = PAGE_H - 346, y0 = PAGE_H - 607;
        Image photo = loadImage(pick(q.getCoverImageKey(), u.getCoverImageKey()));
        if (photo == null) photo = resourceImage("/pdf/cover-default.jpg");
        if (photo != null) fillWithImage(cb, photo, 0, y0, PAGE_W, y1 - y0);
        else sky(cb, 0, y0, PAGE_W, y1 - y0);
        cb.setColorFill(GREEN); cb.rectangle(0, y0 - 4.5f, PAGE_W, 4.5f); cb.fill();

        // prepared for / prepared by
        PdfPTable cards = table(3, 1f, 0.06f, 1f);
        cards.setTotalWidth(CW);
        String attn = join("  \u00B7  ", sameAsClient(q) || blank(q.getContactPerson()) ? "" : "Kind Attn: " + q.getContactPerson(),
                blank(q.getPhone()) ? "" : "Phone: " + q.getPhone());
        String signer = pick(q.getSignatoryName(), u.getSignatoryName());
        String signerTitle = pick(q.getSignatoryTitle(), u.getSignatoryTitle());
        String by = blank(signer) ? "" : signer + (blank(signerTitle) ? "" : "  \u00B7  " + signerTitle);
        cards.addCell(card("PREPARED FOR", s(q.getClientName()), attn, s(q.getClientAddress()), SKY));
        cards.addCell(gap());
        cards.addCell(card("PREPARED BY", s(u.getCompanyName()), by, s(u.getAddress()), GREEN));
        cards.writeSelectedRows(0, -1, LM, PAGE_H - 626, cb);

        // bottom band
        cb.setColorFill(NAVY); cb.rectangle(0, 0, PAGE_W, 42.5f); cb.fill();
        cb.setColorFill(GREEN); cb.rectangle(0, 42.5f, PAGE_W / 2, 4.5f); cb.fill();
        cb.setColorFill(SKY); cb.rectangle(PAGE_W / 2, 42.5f, PAGE_W / 2, 4.5f); cb.fill();
        if (!blank(tagline)) ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(tagline.toUpperCase(), popM(8, WHITE)), LM, 17, 0);
        String contact = join("  \u00B7  ", pick(q.getSignatoryEmail(), u.getSignatoryEmail()), pick(q.getSignatoryPhone(), u.getSignatoryPhone()));
        if (!blank(contact)) ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase(contact, body(9, PALE)), PAGE_W - LM, 17, 0);
    }

    private PdfPCell card(String label, String name, String sub, String address, Color accent) {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPaddingLeft(15); c.setPaddingRight(12); c.setPaddingTop(16); c.setPaddingBottom(14);
        c.addElement(para(label, popB(7.5f, accent), 10, 5));
        c.addElement(para(name, popB(10.5f, NAVY), 14, 2));
        if (!blank(sub)) c.addElement(para(sub, bodyB(9.5f, accent), 12.5f, 3));
        if (!blank(address)) c.addElement(para(address, body(9.5f, TEXT), 12.5f, 0));
        c.setCellEvent((cell, pos, canvases) -> {
            PdfContentByte cb = canvases[PdfPTable.BACKGROUNDCANVAS];
            cb.saveState();
            cb.setColorFill(ICE); cb.roundRectangle(pos.getLeft(), pos.getBottom(), pos.getWidth(), pos.getHeight(), 10); cb.fill();
            cb.setColorFill(accent); cb.roundRectangle(pos.getLeft(), pos.getTop() - 5, pos.getWidth(), 5, 2.5f); cb.fill();
            cb.restoreState();
        });
        return c;
    }

    private void thankYou(PdfWriter w, Quotation q, AppUser u) throws Exception {
        PdfContentByte cb = w.getDirectContent();
        float photoH = PAGE_H * 0.56f, split = PAGE_H - photoH;
        Image photo = loadImage(pick(q.getCoverImageKey(), u.getCoverImageKey()));
        if (photo == null) photo = resourceImage("/pdf/end-default.jpg");
        if (photo != null) fillWithImage(cb, photo, 0, split, PAGE_W, photoH);
        else sky(cb, 0, split, PAGE_W, photoH);
        cb.setColorFill(NAVY); cb.rectangle(0, 0, PAGE_W, split); cb.fill();
        cb.setColorFill(GREEN); cb.rectangle(0, split - 5, PAGE_W / 2, 5); cb.fill();
        cb.setColorFill(SKY); cb.rectangle(PAGE_W / 2, split - 5, PAGE_W / 2, 5); cb.fill();

        // logo on a white card that overlaps the photo
        Image logo = loadImage(u.getLogoKey());
        float cardW = 240, cardH = 84, cx = (PAGE_W - cardW) / 2, cy = split - cardH / 2 - 6;
        cb.setColorFill(WHITE); cb.roundRectangle(cx, cy, cardW, cardH, 14); cb.fill();
        if (logo != null) {
            logo.scaleToFit(cardW - 40, cardH - 28);
            logo.setAbsolutePosition(cx + (cardW - logo.getScaledWidth()) / 2, cy + (cardH - logo.getScaledHeight()) / 2);
            cb.addImage(logo);
        } else {
            ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(s(u.getCompanyName()), mont(14, NAVY)), PAGE_W / 2, cy + cardH / 2 - 5, 0);
        }

        float y = cy - 62;
        ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase("Thank You", mont(44, WHITE)), PAGE_W / 2, y, 0);
        cb.setColorFill(GREEN); cb.rectangle(PAGE_W / 2 - 40, y - 18, 40, 4.5f); cb.fill();
        cb.setColorFill(SKY); cb.rectangle(PAGE_W / 2, y - 18, 40, 4.5f); cb.fill();
        if (!blank(closingLine)) ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(closingLine, popM(13, PALE)), PAGE_W / 2, y - 44, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(s(u.getCompanyName()), popB(14, WHITE)), PAGE_W / 2, y - 76, 0);
        if (!blank(u.getAddress())) ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(u.getAddress(), body(8.5f, PALE)), PAGE_W / 2, 38, 0);
        String contact = join("  \u00B7  ", pick(q.getSignatoryEmail(), u.getSignatoryEmail()), pick(q.getSignatoryPhone(), u.getSignatoryPhone()));
        if (!blank(contact)) ColumnText.showTextAligned(cb, Element.ALIGN_CENTER, new Phrase(contact, body(8.5f, PALE)), PAGE_W / 2, 24, 0);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // contents page and cover letter
    // ---------------------------------------------------------------------------------------------------------------

    private void toc(Document d, Quotation q, List<Chapter> chapters, Map<Integer, Integer> known) throws Exception {
        d.add(para("Table of Contents", mont(22, NAVY), 28, 2));
        d.add(para("Everything in this proposal, at a glance.", pop(10.5f, GREEN), 14, 16));

        PdfPTable t = table(3, 6.5f, 83f, 10.5f);
        for (int i = 0; i < chapters.size(); i++) {
            Color accent = i % 2 == 0 ? GREEN : SKY;
            PdfPCell badge = new PdfPCell(new Phrase(letter(i), mont(10, WHITE)));
            badge.setBorder(Rectangle.NO_BORDER);
            badge.setHorizontalAlignment(Element.ALIGN_CENTER);
            badge.setVerticalAlignment(Element.ALIGN_MIDDLE);
            badge.setFixedHeight(26);
            badge.setCellEvent((cell, pos, cv) -> {
                PdfContentByte cb = cv[PdfPTable.BACKGROUNDCANVAS];
                cb.saveState(); cb.setColorFill(accent);
                cb.roundRectangle(pos.getLeft() + 1, pos.getBottom() + 3, 22, 22, 5); cb.fill();
                cb.restoreState();
            });
            t.addCell(badge);

            PdfPCell title = new PdfPCell(new Phrase(chapters.get(i).title(), popM(10.5f, NAVY)));
            title.setBorder(Rectangle.NO_BORDER);
            title.setVerticalAlignment(Element.ALIGN_MIDDLE);
            title.setPaddingLeft(8);
            title.setFixedHeight(26);
            title.setCellEvent((cell, pos, cv) -> {
                PdfContentByte cb = cv[PdfPTable.BACKGROUNDCANVAS];
                cb.saveState(); cb.setColorStroke(LINE); cb.setLineWidth(1f); cb.setLineDash(1f, 3f);
                cb.moveTo(pos.getLeft(), pos.getBottom() + 5); cb.lineTo(pos.getRight(), pos.getBottom() + 5); cb.stroke();
                cb.restoreState();
            });
            t.addCell(title);

            Integer p = known == null ? null : known.get(i);
            PdfPCell page = new PdfPCell(new Phrase(p == null ? "-" : String.valueOf(p), bodyB(11, NAVY)));
            page.setBorder(Rectangle.NO_BORDER);
            page.setHorizontalAlignment(Element.ALIGN_RIGHT);
            page.setVerticalAlignment(Element.ALIGN_MIDDLE);
            page.setFixedHeight(26);
            t.addCell(page);
        }
        d.add(t);

        d.add(para("Proposal at a glance", popB(10.5f, NAVY), 14, 4));
        BusinessLine line = BusinessLine.of(q.getBusinessLine());
        // money is deliberately not shown on this page: prices are only on the Commercial Offer page
        List<String[]> tiles = new ArrayList<>();
        tiles.add(new String[]{kw(q) + " " + line.unit, "Rated capacity"});
        tiles.add(new String[]{String.valueOf(q.getItems().size()), "Bill-of-material items"});
        if (!blank(q.getRefNo())) tiles.add(new String[]{q.getRefNo(), "Quotation reference"});
        d.add(tiles(tiles.toArray(new String[0][]), true));
    }

    private void letter(Document d, Quotation q, AppUser u) throws Exception {
        LocalDate date = q.getQuoteDate() == null ? LocalDate.now() : q.getQuoteDate();
        boolean gen = genset(q);
        String unit = gen ? "kVA" : "kWp";

        PdfPTable top = table(2, 65f, 35f);
        PdfPCell ref = plain(new Phrase("Ref: " + s(q.getRefNo()), bodyB(10, NAVY)));
        PdfPCell dt = plain(new Phrase("Date: " + date.format(DATE), bodyB(10, NAVY)));
        dt.setHorizontalAlignment(Element.ALIGN_RIGHT);
        top.addCell(ref); top.addCell(dt);
        top.setSpacingAfter(12);
        d.add(top);

        d.add(para("To,", popB(10, GREEN), 14, 2));
        Paragraph to = new Paragraph(14);
        to.add(new Chunk(s(q.getClientName()) + "\n", bodyB(11.5f, NAVY)));
        to.add(new Chunk(s(q.getClientAddress()), body(11, NAVY)));
        to.setSpacingAfter(5);
        d.add(to);
        String contactLine = join("  \u00B7  ", sameAsClient(q) || blank(q.getContactPerson()) ? "" : "Mr./Ms. " + q.getContactPerson(),
                blank(q.getPhone()) ? "" : "Phone: " + q.getPhone());
        if (!blank(contactLine)) d.add(para(contactLine, body(10.5f, TEXT), 14, 12));

        String subject = gen
                ? "Offer for supply, installation and commissioning of a " + kw(q) + " kVA diesel generator set at " + s(q.getProjectLocation()) + "."
                : "Turnkey EPC proposal for developing your proposed " + kw(q) + " kWp grid-connected rooftop solar photovoltaic (PV) power project at " + s(q.getProjectLocation()) + ".";
        PdfPTable box = table(1);
        box.setSpacingAfter(14);
        PdfPCell bc = new PdfPCell();
        bc.setBackgroundColor(ICE);
        bc.setBorder(Rectangle.LEFT);
        bc.setBorderColorLeft(GREEN);
        bc.setBorderWidthLeft(3);
        bc.setPadding(10); bc.setPaddingLeft(14);
        bc.addElement(para("SUBJECT", popB(8, GREEN), 11, 2));
        bc.addElement(para(subject, popB(10.5f, NAVY), 15, 0));
        box.addCell(bc);
        d.add(box);

        Font bf = body(11, TEXT);
        d.add(para("Dear Sir,", bf, 16, 9));
        if (gen) {
            d.add(para("We thank you for your enquiry and the opportunity to submit our offer for a " + kw(q) + " kVA diesel generator set for your requirement at " + s(q.getProjectLocation()) + ".", bf, 16, 9));
            d.add(para("Please find enclosed our techno-commercial offer, covering the genset specification, bill of material, commercial terms and our scope of service.", bf, 16, 9));
            d.add(para("We look forward to your valued order and assure you of our best services at all times.", bf, 16, 9));
        } else {
            d.add(para("We thank you for showing your interest and giving us the opportunity to submit our proposal for developing a " + kw(q) + " " + unit + " (DC) grid-tied rooftop solar system at " + s(q.getProjectLocation()) + ".", bf, 16, 9));
            d.add(para("As desired, we are sending across our offer for design, engineering, procurement, supply, commissioning and testing of the complete system on a total turnkey basis.", bf, 16, 9));
            d.add(para("We look forward to your positive response and to the opportunity of developing a solar photovoltaic power project for your esteemed organisation.", bf, 16, 9));
        }
        d.add(para("Thanking you,\nYours faithfully,", bf, 16, 22));

        String name = pick(q.getSignatoryName(), u.getSignatoryName()), title = pick(q.getSignatoryTitle(), u.getSignatoryTitle());
        String phone = pick(q.getSignatoryPhone(), u.getSignatoryPhone()), mail = pick(q.getSignatoryEmail(), u.getSignatoryEmail());
        Paragraph sig = new Paragraph(15);
        if (!blank(name)) sig.add(new Chunk(name + "\n", popB(12, NAVY)));
        if (!blank(title)) sig.add(new Chunk(title + "\n", pop(9.5f, GREEN)));
        sig.add(new Chunk(s(u.getCompanyName()) + "\n", popB(9.5f, NAVY)));
        if (!blank(u.getAddress())) sig.add(new Chunk(u.getAddress() + "\n", body(9.5f, TEXT)));
        if (!blank(phone)) sig.add(new Chunk("Contact: " + phone + "\n", body(9.5f, TEXT)));
        if (!blank(mail)) sig.add(new Chunk(mail, body(9.5f, SKY)));
        d.add(sig);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // chapter heading and text sections
    // ---------------------------------------------------------------------------------------------------------------

    /** Puts the parts into one cell of a keep-together table: the block stays on a single page when it fits on one. */
    private void keepTogether(Document d, List<Element> parts) throws Exception {
        PdfPTable outer = table(1);
        outer.setKeepTogether(true);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(0);
        c.setPaddingTop(14);
        for (Element e : parts) c.addElement(e);
        outer.addCell(c);
        d.add(outer);
    }

    private static Paragraph spacer(float height) {
        Paragraph p = new Paragraph(" ", body(1, WHITE));
        p.setLeading(height);
        return p;
    }

    /**
     * Chapter heading. {@code inside} = it is part of a kept-together block (no outer spacing);
     * {@code onDrawn} runs when the heading is drawn, which is how the contents page learns the real page number.
     */
    private PdfPTable head(String letter, String title, boolean inside, Runnable onDrawn) {
        PdfPTable t = table(2, 5.7f, 94.3f);
        if (!inside) { t.setSpacingBefore(14); t.setSpacingAfter(8); }
        t.setKeepTogether(true);
        PdfPCell b = new PdfPCell(new Phrase(letter, mont(12, WHITE)));
        b.setBorder(Rectangle.BOTTOM);
        b.setBorderColorBottom(SKY);
        b.setBorderWidthBottom(1.8f);
        b.setHorizontalAlignment(Element.ALIGN_CENTER);
        b.setVerticalAlignment(Element.ALIGN_MIDDLE);
        b.setFixedHeight(28);
        b.setCellEvent((cell, pos, cv) -> {
            PdfContentByte cb = cv[PdfPTable.BACKGROUNDCANVAS];
            cb.saveState(); cb.setColorFill(GREEN);
            cb.roundRectangle(pos.getLeft(), pos.getBottom() + 3, pos.getWidth(), pos.getHeight() - 3, 6); cb.fill();
            cb.restoreState();
            if (onDrawn != null) onDrawn.run();
        });
        PdfPCell c = new PdfPCell(new Phrase(title, mont(title.length() > 50 ? 11 : 12.5f, NAVY)));
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColorBottom(LINE);
        c.setBorderWidthBottom(1.2f);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setPaddingLeft(10);
        c.setFixedHeight(28);
        t.addCell(b);
        t.addCell(c);
        return t;
    }

    /** Text, table or payment content of one section, followed by its photos. */
    private void textSection(Sink d, QuoteSection sec, Quotation q) throws Exception {
        String text = fill(sec.getContent(), q);
        String title = s(sec.getTitle()).toLowerCase();
        if ("PARAGRAPH".equals(sec.getStyle())) {
            paragraphs(d, text);
        } else if ("TABLE".equals(sec.getStyle())) {
            termsTable(d, text);
        } else if (title.contains("payment") && payment(d, text)) {
            // drawn as milestones
        } else if (title.contains("inclusion")) {
            inclusions(d, text);
        } else {
            bullets(d, text);
        }
        // every section (System Description included): all the text first, then the photos as one tidy row of tiles
        images(d, sec.getImageKeys(), sec.getImageColumns(), false);
    }

    private void bullets(Sink d, String text) throws Exception {
        for (String line : lines(text)) {
            Paragraph p = new Paragraph(15);
            p.add(new Chunk("\u2022  ", bodyB(12, GREEN)));
            p.add(new Chunk(line, body(10.5f, TEXT)));
            p.setIndentationLeft(13);
            p.setFirstLineIndent(-13);
            p.setSpacingAfter(4);
            d.add(p);
        }
    }

    private void paragraphs(Sink d, String text) throws Exception {
        for (String line : lines(text)) d.add(para(line, body(10.5f, TEXT), 15, 7));
    }


    /** "Topic | Details" per line, as a numbered table. A line without "|" is a details cell on its own. */
    private void termsTable(Sink d, String text) throws Exception {
        PdfPTable t = table(3, 6f, 24f, 70f);
        t.setHeaderRows(1);
        t.addCell(th("Sr.", Element.ALIGN_CENTER)); t.addCell(th("Topic", Element.ALIGN_LEFT)); t.addCell(th("Details", Element.ALIGN_LEFT));
        int n = 0;
        for (String line : lines(text)) {
            String topic = "", detail = line;
            int p = line.indexOf('|');
            if (p >= 0) { topic = line.substring(0, p).trim(); detail = line.substring(p + 1).trim(); }
            // an unfilled "[Add ... under Settings]" placeholder must not reach the client
            if (detail.startsWith("[") && detail.endsWith("]")) continue;
            boolean z = n % 2 == 1;
            n++;
            t.addCell(td(new Phrase(String.valueOf(n), bodyB(9.5f, NAVY)), Element.ALIGN_CENTER, z));
            t.addCell(td(new Phrase(topic, bodyB(9.5f, NAVY)), Element.ALIGN_LEFT, z));
            PdfPCell dc = td(new Phrase(detail, body(9.5f, TEXT)), Element.ALIGN_LEFT, z);
            if (topic.toLowerCase().contains("bank")) dc.setBackgroundColor(MINT);
            t.addCell(dc);
        }
        d.add(t);
    }

    private static final Pattern PCT = Pattern.compile("(\\d{1,3}(?:\\.\\d+)?)\\s*%");

    /**
     * Payment terms written as one milestone per line with a percentage ("First milestone payment - 80%: advance with the
     * work order") are drawn as a split bar plus milestone rows. Returns false when a line has no percentage, so the
     * section is printed as plain bullets instead.
     */
    private boolean payment(Sink d, String text) throws Exception {
        List<String[]> rows = new ArrayList<>();     // label, percentage, description
        int n = 0;
        for (String line : lines(text)) {
            Matcher m = PCT.matcher(line);
            if (!m.find()) return false;
            n++;
            String label, desc;
            int colon = line.indexOf(':');
            if (colon > m.end() - 1) {
                label = line.substring(0, colon).replace(m.group(), "").replaceAll("[\\s\\-\u2013:]+$", "").trim();
                desc = line.substring(colon + 1).trim();
            } else {
                label = "";
                desc = (line.substring(0, m.start()) + line.substring(m.end())).replaceAll("^[\\s\\-\u2013:]+", "").trim();
            }
            if (label.isEmpty()) label = "Milestone " + n;
            if (!desc.isEmpty()) desc = Character.toUpperCase(desc.charAt(0)) + desc.substring(1);
            rows.add(new String[]{label, m.group(1), desc});
        }
        if (rows.isEmpty()) return false;
        double total = 0;
        for (String[] r : rows) total += Double.parseDouble(r[1]);
        if (total <= 0) return false;

        Color[] palette = {GREEN, SKY, NAVY, GREY};
        float[] ws = new float[rows.size()];
        PdfPTable bar = table(rows.size());
        for (int i = 0; i < rows.size(); i++) ws[i] = (float) Math.max(6, Double.parseDouble(rows.get(i)[1]) / total * 100);
        widths(bar, ws);
        bar.setSpacingAfter(8);
        for (int i = 0; i < rows.size(); i++) {
            double pv = Double.parseDouble(rows.get(i)[1]);
            PdfPCell c = new PdfPCell(new Phrase(rows.get(i)[1] + "%", mont(pv < 8 ? 8 : 11, WHITE)));
            c.setBorder(Rectangle.NO_BORDER);
            c.setBackgroundColor(palette[i % palette.length]);
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            c.setVerticalAlignment(Element.ALIGN_MIDDLE);
            c.setFixedHeight(28);
            bar.addCell(c);
        }
        d.add(bar);

        PdfPTable t = table(2, 16f, 84f);
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            PdfPCell pc = new PdfPCell(new Phrase(r[1] + "%", mont(14, WHITE)));
            pc.setBackgroundColor(palette[i % palette.length]);
            pc.setBorder(Rectangle.BOTTOM); pc.setBorderColor(WHITE); pc.setBorderWidth(1.5f);
            pc.setHorizontalAlignment(Element.ALIGN_CENTER);
            pc.setVerticalAlignment(Element.ALIGN_MIDDLE);
            pc.setPaddingTop(8); pc.setPaddingBottom(8);
            t.addCell(pc);
            PdfPCell dc = new PdfPCell();
            dc.setBackgroundColor(ICE);
            dc.setBorder(Rectangle.BOTTOM); dc.setBorderColor(WHITE); dc.setBorderWidth(1.5f);
            dc.setPaddingLeft(10); dc.setPaddingTop(7); dc.setPaddingBottom(7); dc.setPaddingRight(8);
            dc.setVerticalAlignment(Element.ALIGN_MIDDLE);
            dc.addElement(para(r[0], bodyB(10, NAVY), 13, 1));
            if (!blank(r[2])) dc.addElement(para(r[2], body(10, TEXT), 13, 0));
            t.addCell(dc);
        }
        d.add(t);
        return true;
    }

    /** Inclusions as tick cards, two per row. */
    private void inclusions(Sink d, String text) throws Exception {
        List<String> ls = lines(text);
        PdfPTable t = table(3, 1f, 0.05f, 1f);
        t.setSpacingAfter(4);
        for (int i = 0; i < ls.size(); i++) {
            Color accent = i % 2 == 0 ? GREEN : SKY;
            PdfPCell c = new PdfPCell();
            c.setBorder(Rectangle.NO_BORDER);
            c.setPaddingLeft(40); c.setPaddingRight(10); c.setPaddingTop(11); c.setPaddingBottom(11);
            c.setVerticalAlignment(Element.ALIGN_MIDDLE);
            c.addElement(para(ls.get(i), body(10.5f, NAVY), 14, 0));
            c.setCellEvent(checkCard(accent));
            t.addCell(c);
            if (i % 2 == 0) t.addCell(gap());
        }
        if (ls.size() % 2 == 1) t.addCell(plain(new Phrase("")));   // complete the last row
        d.add(t);
    }

    private PdfPCellEvent checkCard(Color accent) {
        return (cell, pos, cv) -> {
            PdfContentByte cb = cv[PdfPTable.BACKGROUNDCANVAS];
            cb.saveState();
            // the 6 pt strip left empty at the bottom of each card is the gap between rows
            cb.setColorFill(ICE); cb.roundRectangle(pos.getLeft(), pos.getBottom() + 6, pos.getWidth(), pos.getHeight() - 6, 8); cb.fill();
            float cx = pos.getLeft() + 20, cy = pos.getTop() - 20;
            cb.setColorFill(accent); cb.circle(cx, cy, 8.5f); cb.fill();
            cb.setColorStroke(WHITE); cb.setLineWidth(1.6f); cb.setLineCap(1); cb.setLineJoin(1);
            cb.moveTo(cx - 3.8f, cy - 0.2f); cb.lineTo(cx - 1.1f, cy - 3f); cb.lineTo(cx + 4f, cy + 3.2f); cb.stroke();
            cb.restoreState();
        };
    }

    // ---------------------------------------------------------------------------------------------------------------
    // BOM and price tables
    // ---------------------------------------------------------------------------------------------------------------

    private void bom(Document d, Quotation q) throws Exception {
        boolean prices = q.isShowItemPrices();
        boolean photos = q.getItems().stream().anyMatch(i -> !blank(i.getImageKey()));
        List<String> heads = new ArrayList<>(List.of("Sr.", "Equipment", "Specification", "Make", "UoM", "Qty"));
        List<Float> ws = new ArrayList<>(List.of(5f, 22f, 29f, 14f, 7f, 7f));
        if (prices) { heads.add("Amount (\u20B9)"); ws.add(14f); }
        if (photos) { heads.add("Photo"); ws.add(15f); }

        PdfPTable t = table(heads.size());
        float[] wa = new float[ws.size()];
        for (int i = 0; i < wa.length; i++) wa[i] = ws.get(i);
        widths(t, wa);
        t.setHeaderRows(1);
        for (int i = 0; i < heads.size(); i++) {
            String h = heads.get(i);
            boolean centre = i == 0 || i >= 4 && !h.startsWith("Amount");
            t.addCell(th(h, h.startsWith("Amount") ? Element.ALIGN_RIGHT : centre ? Element.ALIGN_CENTER : Element.ALIGN_LEFT));
        }
        int n = 0;
        for (QuoteItem i : q.getItems()) {
            boolean z = n++ % 2 == 1;
            t.addCell(td(new Phrase(String.valueOf(i.getSno()), bodyB(9.5f, NAVY)), Element.ALIGN_CENTER, z));
            t.addCell(td(new Phrase(s(i.getEquipment()), bodyB(9.5f, NAVY)), Element.ALIGN_LEFT, z));
            t.addCell(td(new Phrase(s(i.getSpecification()), body(9.5f, TEXT)), Element.ALIGN_LEFT, z));
            t.addCell(td(new Phrase(s(i.getMake()), body(9.5f, TEXT)), Element.ALIGN_LEFT, z));
            t.addCell(td(new Phrase(s(i.getUom()), body(9.5f, TEXT)), Element.ALIGN_CENTER, z));
            t.addCell(td(new Phrase(i.getQty() == null ? "" : i.getQty().stripTrailingZeros().toPlainString(), bodyB(9.5f, NAVY)), Element.ALIGN_CENTER, z));
            if (prices) t.addCell(td(new Phrase(inr(i.getAmount()), bodyB(9.5f, NAVY)), Element.ALIGN_RIGHT, z));
            if (photos) {
                PdfPCell c = td(new Phrase(""), Element.ALIGN_CENTER, z);
                try {
                    if (!blank(i.getImageKey())) {
                        Image img = Image.getInstance(storage.load(i.getImageKey()));
                        img.scaleToFit(70, 70);
                        c.addElement(img);
                    }
                } catch (Exception ignored) { /* a missing photo should not break the whole PDF */ }
                t.addCell(c);
            }
        }
        d.add(t);
    }

    /**
     * Commercial offer: component table, total row, then the final price in large type.
     * The price shown is Total = basic cost + GST (computed by Quotation.getTotal()); basic cost and GST are not printed.
     */
    private void offer(Document d, Quotation q) throws Exception {
        String gstText = q.getGstPercent() == null ? "0" : q.getGstPercent().stripTrailingZeros().toPlainString();
        String total = "\u20B9 " + priceText(q.getTotal());

        d.add(para("Consolidated customer-facing price \u2013 INR (Inclusive of GST)", popB(10.5f, GREEN), 14, 8));

        PdfPTable t = table(2, 70f, 30f);
        t.setKeepTogether(true);
        t.addCell(th("Project component", Element.ALIGN_LEFT));
        t.addCell(th("Price (INR)", Element.ALIGN_LEFT));
        String work = genset(q)
                ? "Supply, installation & commissioning of " + kw(q) + " kVA diesel generator set with acoustic enclosure and control panel as per BOM."
                : "Design, engineering, supply, installation & commissioning of " + kw(q) + " kW on-grid system as per plant layout & BOM.";
        PdfPCell wc = td(new Phrase(work, bodyB(10.5f, NAVY)), Element.ALIGN_LEFT, false);
        wc.setPaddingTop(10); wc.setPaddingBottom(10);
        t.addCell(wc);
        PdfPCell pc = td(new Phrase(total, bodyB(10.5f, NAVY)), Element.ALIGN_LEFT, false);
        pc.setPaddingTop(10); pc.setPaddingBottom(10);
        t.addCell(pc);
        t.addCell(totalCell(new Phrase("TOTAL PROJECT PRICE (Incl. GST)", bodyB(11, WHITE)), Element.ALIGN_LEFT));
        t.addCell(totalCell(new Phrase(total, bodyB(11, WHITE)), Element.ALIGN_LEFT));
        d.add(t);

        Paragraph label = para("TOTAL PROJECT PRICE", popB(10, GREY), 14, 4);
        label.setAlignment(Element.ALIGN_CENTER);
        label.setSpacingBefore(18);
        d.add(label);
        Paragraph big = para(total, mont(32, GREEN), 40, 6);
        big.setAlignment(Element.ALIGN_CENTER);
        d.add(big);
        Paragraph words = para("(" + PdfService.rupeesInWords(q.getTotal()) + ")", bodyI(10, GREY), 14, 12);
        words.setAlignment(Element.ALIGN_CENTER);
        d.add(words);

        d.add(para("Project Price Breakdown (Inclusive of GST)", popB(9, GREY), 12, 1));
        d.add(para("Note: Amounts are in Indian rupees. The total is the basic cost plus GST at " + gstText + "%.", body(9.5f, GREY), 12.5f, 0));
    }

    private static boolean nextIsBom(List<Chapter> chapters, int i) {
        return i + 1 < chapters.size() && chapters.get(i + 1).section() != null && "BOM".equals(chapters.get(i + 1).section().getKind());
    }

    private static String rentalUnits(Quotation q) {
        return q.getRentalQuantity() != null && q.getRentalQuantity() > 1 ? q.getRentalQuantity() + " x " : "";
    }

    private static String plainNumber(BigDecimal v) { return v == null ? "" : v.stripTrailingZeros().toPlainString(); }

    /** Rental offer: what the customer pays per genset and what that covers. Rent is never added up into a project price. */
    private void rentalTerms(Document d, Quotation q) throws Exception {
        boolean day = "DAY".equals(q.getRentBasis());
        String per = day ? "per day" : "per month";
        String gstText = q.getGstPercent() == null ? null : plainNumber(q.getGstPercent());
        int qty = q.getRentalQuantity() == null ? 1 : q.getRentalQuantity();
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"Genset", (qty > 1 ? qty + " x " : "") + kw(q) + " kVA diesel generator set"});
        rows.add(new String[]{"Rent", "\u20B9 " + priceText(q.getRentAmount()) + " " + per + (qty > 1 ? " per genset" : "")});
        if (q.getRentalPeriod() != null) rows.add(new String[]{"Rental period", q.getRentalPeriod() + (day ? " day" : " month") + (q.getRentalPeriod() == 1 ? "" : "s")});
        if (q.getHoursIncluded() != null) rows.add(new String[]{"Running hours included", plainNumber(q.getHoursIncluded()) + " hours " + per});
        if (q.getExtraHourRate() != null) rows.add(new String[]{"Extra running hours", "\u20B9 " + priceText(q.getExtraHourRate()) + " per hour"});
        rows.add(new String[]{"Diesel", "OWNER".equals(q.getFuelBy()) ? "Supplied by us and billed on actual consumption" : "In the customer's scope"});
        if (q.getDepositAmount() != null && q.getDepositAmount().signum() > 0)
            rows.add(new String[]{"Security deposit", "\u20B9 " + priceText(q.getDepositAmount()) + (qty > 1 ? " per genset" : "") + ", refundable after return of the genset"});
        rows.add(new String[]{"GST", "GST extra as applicable" + (gstText == null ? "" : " (at present " + gstText + "%)")});

        PdfPTable t = table(2, 34f, 66f);
        t.setKeepTogether(true);
        t.addCell(th("Rental terms", Element.ALIGN_LEFT));
        t.addCell(th("", Element.ALIGN_LEFT));
        int n = 0;
        for (String[] r : rows) {
            boolean z = n++ % 2 == 1;
            t.addCell(td(new Phrase(r[0], bodyB(10.5f, NAVY)), Element.ALIGN_LEFT, z));
            t.addCell(td(new Phrase(r[1], body(10.5f, TEXT)), Element.ALIGN_LEFT, z));
        }
        d.add(t);
        d.add(para("Rent is charged " + per + " from the day of dispatch until the genset is returned.", body(9.5f, GREY), 12.5f, 0));
    }

    /** Under the one-time charges of a rental offer: their total with GST (the rent is not part of it). */
    private void chargesTotal(Document d, Quotation q) throws Exception {
        if (!q.isShowItemPrices()) return;
        String gstText = q.getGstPercent() == null ? "0" : plainNumber(q.getGstPercent());
        PdfPTable t = table(2, 70f, 30f);
        t.setKeepTogether(true);
        t.setSpacingBefore(6);
        t.addCell(td(new Phrase("Charges before GST", body(10, TEXT)), Element.ALIGN_LEFT, false));
        t.addCell(td(new Phrase("\u20B9 " + priceText(q.getSubtotal()), bodyB(10, NAVY)), Element.ALIGN_RIGHT, false));
        t.addCell(td(new Phrase("GST at " + gstText + "%", body(10, TEXT)), Element.ALIGN_LEFT, false));
        t.addCell(td(new Phrase("\u20B9 " + priceText(q.getGstAmount()), bodyB(10, NAVY)), Element.ALIGN_RIGHT, false));
        t.addCell(totalCell(new Phrase("One-time charges payable (Incl. GST)", bodyB(11, WHITE)), Element.ALIGN_LEFT));
        t.addCell(totalCell(new Phrase("\u20B9 " + priceText(q.getTotal()), bodyB(11, WHITE)), Element.ALIGN_RIGHT));
        d.add(t);
    }

    /** 5,56,00,000 for whole rupees, 5,56,00,000.50 when there are paise. */
    private static String priceText(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().scale() <= 0 ? whole(v.doubleValue()) : inr(v);
    }

    private PdfPCell totalCell(Phrase p, int align) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.NO_BORDER);
        c.setBackgroundColor(GREEN);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setPaddingTop(7); c.setPaddingBottom(7); c.setPaddingLeft(7); c.setPaddingRight(7);
        return c;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // generation and environmental impact (solar only, switch off with app.pdf.generation.enabled=false)
    // ---------------------------------------------------------------------------------------------------------------

    private void generation(Document d, Quotation q) throws Exception {
        double kwp = q.getCapacityKw().doubleValue();
        double annual = kwp * yieldKwhPerKwp;
        double tonnes = annual * emissionKgPerKwh / 1000.0;
        double trees = treeKgPerYear > 0 ? annual * emissionKgPerKwh / treeKgPerYear : 0;
        double shareSum = 0;
        for (double v : MONTH_SHARE) shareSum += v;
        long[] monthly = new long[12];
        for (int i = 0; i < 12; i++) monthly[i] = Math.round(annual * MONTH_SHARE[i] / shareSum);

        String where = blank(q.getProjectLocation()) ? "" : " at " + q.getProjectLocation();
        d.add(para("Estimated monthly energy from the proposed " + kw(q) + " kWp rooftop plant" + where
                + ". Figures are indicative planning values based on typical site conditions and are not a generation guarantee.", body(10.5f, TEXT), 15, 6));
        d.add(tiles(new String[][]{
                {"\u2248 " + whole(annual) + " kWh", "Estimated annual generation"},
                {"\u2248 " + whole(annual / 365.0) + " kWh", "Average daily generation"},
                {whole(yieldKwhPerKwp), "kWh per kWp per year (assumed)"}}, false));

        d.add(para("Estimated monthly generation (kWh) \u2013 highest three months in green", popB(10, NAVY), 14, 4));
        PdfPTable chart = table(1);
        PdfPCell cc = new PdfPCell(new Phrase(""));
        cc.setBorder(Rectangle.NO_BORDER);
        cc.setFixedHeight(190);
        cc.setCellEvent(chartEvent(monthly));
        chart.addCell(cc);
        chart.setSpacingAfter(8);
        d.add(chart);

        d.add(para("Environmental impact \u2013 every year", popB(10, NAVY), 14, 2));
        d.add(tiles(new String[][]{
                {"\u2248 " + oneDecimal(tonnes) + " t", "CO\u2082 emissions avoided per year"},
                {"\u2248 " + whole(trees), "tree-equivalents of CO\u2082 absorbed per year"},
                {"Clean", "Zero-fuel, zero-emission generation"}}, true));
        d.add(para("Assumptions: specific yield " + whole(yieldKwhPerKwp) + " kWh/kWp/year; grid emission factor " + trimmed(emissionKgPerKwh)
                + " kg CO\u2082/kWh; about " + trimmed(treeKgPerYear) + " kg CO\u2082 absorbed per tree per year. Actual results depend on site shading, weather, grid availability and operation; monthly values are rounded.",
                body(9, GREY), 12, 0));
    }

    private PdfPCellEvent chartEvent(long[] vals) {
        return (cell, pos, cv) -> {
            PdfContentByte bg = cv[PdfPTable.BACKGROUNDCANVAS], tx = cv[PdfPTable.TEXTCANVAS];
            float left = pos.getLeft() + 38, right = pos.getRight() - 4, bottom = pos.getBottom() + 20, top = pos.getTop() - 16;
            long max = 0;
            for (long v : vals) max = Math.max(max, v);
            double raw = Math.max(1, max) / 4.0, mag = Math.pow(10, Math.floor(Math.log10(raw)));
            double step = mag;
            for (double m : new double[]{1, 2, 2.5, 5, 10}) { step = m * mag; if (step >= raw) break; }
            double axisMax = Math.ceil(max / step) * step;
            if (axisMax <= 0) axisMax = step;
            bg.saveState();
            bg.setColorStroke(LINE); bg.setLineWidth(0.5f);
            for (double g = 0; g <= axisMax + 0.001; g += step) {
                float y = bottom + (float) ((top - bottom) * g / axisMax);
                bg.moveTo(left, y); bg.lineTo(right, y); bg.stroke();
                ColumnText.showTextAligned(tx, Element.ALIGN_RIGHT, new Phrase(whole(g), body(7.5f, GREY)), left - 5, y - 2.5f, 0);
            }
            long[] sorted = vals.clone();
            java.util.Arrays.sort(sorted);
            long third = sorted[sorted.length - 3];
            float slot = (right - left) / vals.length;
            for (int i = 0; i < vals.length; i++) {
                float bw = slot * 0.64f, x = left + i * slot + slot * 0.18f;
                float h = (float) ((top - bottom) * vals[i] / axisMax);
                bg.setColorFill(vals[i] >= third ? GREEN : SKY);
                bg.roundRectangle(x, bottom, bw, h, 2.5f); bg.fill();
                bg.rectangle(x, bottom, bw, Math.min(h, 4)); bg.fill();
                ColumnText.showTextAligned(tx, Element.ALIGN_CENTER, new Phrase(whole(vals[i]), bodyB(7.5f, NAVY)), x + bw / 2, bottom + h + 3, 0);
                ColumnText.showTextAligned(tx, Element.ALIGN_CENTER, new Phrase(MONTHS[i], body(8, GREY)), x + bw / 2, bottom - 12, 0);
            }
            bg.restoreState();
        };
    }




    // ---------------------------------------------------------------------------------------------------------------
    // photos and sign-off
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Photos under a section as a neat grid of tiles that all have the same fixed size (like a brochure):
     * 1 photo = full width, otherwise 2 or 3 per row as chosen in the editor. Photos are cropped to fill their tile.
     * A technical diagram ({@code diagram}) is shown whole instead, centred on a light panel, so nothing is cut off.
     */
    private void images(Sink d, List<String> keys, int cols, boolean diagram) throws Exception {
        if (keys == null || keys.isEmpty()) return;
        List<Image> imgs = new ArrayList<>();
        for (String k : keys) { Image im = loadImage(k); if (im != null) imgs.add(im); }
        if (imgs.isEmpty()) return;
        int c = (imgs.size() == 1 || diagram) ? 1 : Math.max(1, Math.min(3, cols));
        float tile = c == 1 ? 190f : c == 2 ? 150f : 108f;
        float[] ws = new float[c * 2 - 1];
        for (int i = 0; i < ws.length; i++) ws[i] = i % 2 == 0 ? 1f : 0.04f;
        PdfPTable t = table(ws.length, ws);
        t.setSpacingBefore(4);
        int slots = (imgs.size() + c - 1) / c * c;
        for (int i = 0; i < slots; i++) {
            if (i < imgs.size()) {
                PdfPCell cell = new PdfPCell(new Phrase(""));
                cell.setBorder(Rectangle.NO_BORDER);
                cell.setFixedHeight(tile + 8);               // 8 pt below each row is the gap between rows
                cell.setCellEvent(photoEvent(imgs.get(i), diagram));
                t.addCell(cell);
            } else {
                PdfPCell empty = plain(new Phrase(""));
                empty.setFixedHeight(tile + 8);
                t.addCell(empty);
            }
            if (i % c != c - 1) t.addCell(gap());
        }
        d.add(t);
    }

    private PdfPCellEvent photoEvent(Image img, boolean contain) {
        return (cell, pos, cv) -> {
            PdfContentByte cb = cv[PdfPTable.BACKGROUNDCANVAS];
            float x = pos.getLeft(), y = pos.getBottom() + 8, w = pos.getWidth(), h = pos.getHeight() - 8;
            cb.saveState();
            cb.roundRectangle(x, y, w, h, 8);
            cb.clip();
            cb.newPath();
            if (contain) { cb.setColorFill(ICE); cb.rectangle(x, y, w, h); cb.fill(); }
            float pad = contain ? 8 : 0, bw = w - 2 * pad, bh = h - 2 * pad;
            float scale = contain ? Math.min(bw / img.getWidth(), bh / img.getHeight()) : Math.max(bw / img.getWidth(), bh / img.getHeight());
            float iw = img.getWidth() * scale, ih = img.getHeight() * scale;
            try {
                img.scaleAbsolute(iw, ih);
                img.setAbsolutePosition(x + (w - iw) / 2, y + (h - ih) / 2);
                cb.addImage(img);
            } catch (Exception ignored) { /* a bad photo must not break the PDF */ }
            cb.restoreState();
        };
    }

    private void signOff(Sink d, Quotation q, AppUser u) throws Exception {
        String name = pick(q.getSignatoryName(), u.getSignatoryName()), title = pick(q.getSignatoryTitle(), u.getSignatoryTitle());
        String phone = pick(q.getSignatoryPhone(), u.getSignatoryPhone());
        d.add(spacer(16));
        PdfPTable t = table(1);
        t.setKeepTogether(true);
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.LEFT);
        c.setBorderColorLeft(GREEN);
        c.setBorderWidthLeft(3);
        c.setPaddingLeft(12); c.setPaddingTop(2); c.setPaddingBottom(2);
        c.addElement(para("Thanks & regards,", pop(10, GREY), 14, 2));
        c.addElement(para(s(u.getCompanyName()), popB(11, NAVY), 15, 1));
        if (!blank(name)) c.addElement(para(name + (blank(title) ? "" : "  \u00B7  " + title), popB(10, GREEN), 14, 1));
        if (!blank(phone)) c.addElement(para("Mobile: " + phone, body(9.5f, TEXT), 13, 0));
        t.addCell(c);
        d.add(t);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------------------------------------------------

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static String s(String v) { return v == null ? "" : v; }
    private static String pick(String a, String b) { return blank(a) ? s(b) : a; }
    private static String letter(int i) { return i < 26 ? String.valueOf((char) ('A' + i)) : String.valueOf(i + 1); }
    /** True when the contact person is just the client name again (so it is not printed twice). */
    private static boolean sameAsClient(Quotation q) { return s(q.getContactPerson()).trim().equalsIgnoreCase(s(q.getClientName()).trim()); }
    private static boolean genset(Quotation q) { return BusinessLine.of(q.getBusinessLine()) == BusinessLine.GENSET; }
    private static String kw(Quotation q) { return q.getCapacityKw() == null ? "" : q.getCapacityKw().stripTrailingZeros().toPlainString(); }

    private static String join(String sep, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) { if (blank(p)) continue; if (sb.length() > 0) sb.append(sep); sb.append(p.trim()); }
        return sb.toString();
    }

    private static String oneDecimal(double v) { return String.format(java.util.Locale.ENGLISH, "%.1f", v); }
    private static String trimmed(double v) { return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString(); }

    private static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        for (String l : s(text).split("\\R")) if (!l.isBlank()) out.add(l.trim());
        return out;
    }

    private static String fill(String text, Quotation q) {
        return s(text).replace("{capacity}", kw(q)).replace("{location}", s(q.getProjectLocation())).replace("{client}", s(q.getClientName()));
    }

    private Image loadImage(String key) {
        if (blank(key)) return null;
        try { return Image.getInstance(storage.load(key)); } catch (Exception e) { return null; }
    }

    private static Image resourceImage(String path) {
        try (InputStream in = QuotationPdfRenderer.class.getResourceAsStream(path)) {
            return in == null ? null : Image.getInstance(in.readAllBytes());
        } catch (Exception e) { return null; }
    }

    /** Scales the image to cover the box completely and crops what sticks out. */
    private static void fillWithImage(PdfContentByte cb, Image img, float x, float y, float w, float h) throws Exception {
        float scale = Math.max(w / img.getWidth(), h / img.getHeight());
        float iw = img.getWidth() * scale, ih = img.getHeight() * scale;
        cb.saveState();
        cb.rectangle(x, y, w, h);
        cb.clip();
        cb.newPath();
        img.scaleAbsolute(iw, ih);
        img.setAbsolutePosition(x + (w - iw) / 2, y + (h - ih) / 2);
        cb.addImage(img);
        cb.restoreState();
    }

    /** Fallback when there is no photo: a sky-blue to ice-blue gradient. */
    private static void sky(PdfContentByte cb, float x, float y, float w, float h) {
        int steps = 48;
        cb.saveState();
        for (int i = 0; i < steps; i++) {
            float f = i / (float) (steps - 1);
            cb.setColorFill(new Color(Math.round(SKY.getRed() + (ICE.getRed() - SKY.getRed()) * f),
                    Math.round(SKY.getGreen() + (ICE.getGreen() - SKY.getGreen()) * f),
                    Math.round(SKY.getBlue() + (ICE.getBlue() - SKY.getBlue()) * f)));
            cb.rectangle(x, y + h - (i + 1) * h / steps, w, h / steps + 0.6f);
            cb.fill();
        }
        cb.restoreState();
    }
}
