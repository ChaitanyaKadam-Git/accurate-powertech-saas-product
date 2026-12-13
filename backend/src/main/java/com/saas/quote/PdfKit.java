package com.saas.quote;

import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPCellEvent;
import com.lowagie.text.pdf.PdfPTable;
import java.awt.Color;
import java.io.InputStream;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Look and feel of the quotation PDF: brand colours, embedded brand fonts and small drawing helpers.
 * Fonts live in src/main/resources/fonts (Montserrat, Poppins, Carlito - all SIL Open Font License).
 * Carlito is the Lato-based body face (metric-compatible with Calibri); it has the rupee sign.
 */
final class PdfKit {
    private PdfKit() {}

    // ---- brand colours (Accurate Powertech visual identity) ----
    static final Color NAVY = new Color(0x10, 0x2B, 0x46), SKY = new Color(0x35, 0xA9, 0xE8), GREEN = new Color(0x19, 0xA7, 0x7A),
            ICE = new Color(0xEA, 0xF6, 0xFD), WHITE = Color.WHITE,
            TEXT = new Color(0x2B, 0x3F, 0x52), GREY = new Color(0x6B, 0x7C, 0x8C), LINE = new Color(0xCF, 0xE6, 0xF5),
            MINT = new Color(0xE3, 0xF5, 0xEE), PALE = new Color(0xBF, 0xE3, 0xF7);

    // ---- fonts ----
    private static final BaseFont MONT_XB = load("Montserrat-ExtraBold.ttf"), POP_B = load("Poppins-Bold.ttf"),
            POP_M = load("Poppins-Medium.ttf"), POP = load("Poppins-Regular.ttf"),
            BODY = load("Carlito-Regular.ttf"), BODY_B = load("Carlito-Bold.ttf"), BODY_I = load("Carlito-Italic.ttf");

    private static BaseFont load(String name) {
        try (InputStream in = PdfKit.class.getResourceAsStream("/fonts/" + name)) {
            if (in == null) throw new IllegalStateException("Font file missing: /fonts/" + name);
            return BaseFont.createFont(name, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, in.readAllBytes(), null);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot load font " + name, e);
        }
    }

    static Font mont(float size, Color c) { return new Font(MONT_XB, size, Font.NORMAL, c); }
    static Font popB(float size, Color c) { return new Font(POP_B, size, Font.NORMAL, c); }
    static Font popM(float size, Color c) { return new Font(POP_M, size, Font.NORMAL, c); }
    static Font pop(float size, Color c) { return new Font(POP, size, Font.NORMAL, c); }
    static Font body(float size, Color c) { return new Font(BODY, size, Font.NORMAL, c); }
    static Font bodyB(float size, Color c) { return new Font(BODY_B, size, Font.NORMAL, c); }
    static Font bodyI(float size, Color c) { return new Font(BODY_I, size, Font.NORMAL, c); }
    static float width(Font f, String s) { return f.getBaseFont().getWidthPoint(s, f.getSize()); }

    // ---- number formats (Indian digit grouping, e.g. 12,34,567.00) ----
    static String inr(java.math.BigDecimal v) {
        NumberFormat f = NumberFormat.getNumberInstance(new Locale("en", "IN"));
        f.setMinimumFractionDigits(2);
        f.setMaximumFractionDigits(2);
        return f.format(v == null ? java.math.BigDecimal.ZERO : v);
    }

    static String whole(double v) {
        NumberFormat f = NumberFormat.getIntegerInstance(new Locale("en", "IN"));
        return f.format(Math.round(v));
    }

    static String rupees(java.math.BigDecimal v) { return "\u20B9 " + inr(v); }

    // ---- table helpers ----
    static void widths(PdfPTable t, float... w) {
        try { t.setWidths(w); } catch (DocumentException e) { throw new IllegalStateException(e); }
    }

    static PdfPTable table(int cols, float... w) {
        PdfPTable t = new PdfPTable(cols);
        t.setWidthPercentage(100);
        if (w.length > 0) widths(t, w);
        return t;
    }

    static PdfPCell plain(Phrase p) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.NO_BORDER);
        return c;
    }

    static PdfPCell gap() {
        PdfPCell c = new PdfPCell(new Phrase(""));
        c.setBorder(Rectangle.NO_BORDER);
        return c;
    }

    /** Header cell of a data table: navy, white Poppins. */
    static PdfPCell th(String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text, popM(8.5f, WHITE)));
        c.setBackgroundColor(NAVY);
        c.setBorder(Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setPaddingTop(6); c.setPaddingBottom(6); c.setPaddingLeft(7); c.setPaddingRight(7);
        return c;
    }

    /** Body cell of a data table: zebra background on odd data rows, thin light line underneath. */
    static PdfPCell td(Phrase p, int align, boolean zebra) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColor(LINE);
        c.setBorderWidth(0.5f);
        if (zebra) c.setBackgroundColor(ICE);
        c.setHorizontalAlignment(align);
        c.setVerticalAlignment(Element.ALIGN_MIDDLE);
        c.setLeading(0f, 1.2f);
        c.setPaddingTop(5); c.setPaddingBottom(5.5f); c.setPaddingLeft(7); c.setPaddingRight(7);
        return c;
    }

    static Paragraph para(String text, Font f, float leading, float after) {
        Paragraph p = new Paragraph(text, f);
        p.setLeading(leading);
        p.setSpacingAfter(after);
        return p;
    }

    // ---- cell events (rounded backgrounds) ----
    /** Rounded rectangle behind a cell, with an optional coloured edge (left or bottom). */
    static PdfPCellEvent rounded(Color fill, float radius, Color accent, boolean accentLeft) {
        return (cell, pos, canvases) -> {
            PdfContentByte cb = canvases[PdfPTable.BACKGROUNDCANVAS];
            cb.saveState();
            if (accent != null && accentLeft) {
                cb.setColorFill(accent);
                cb.roundRectangle(pos.getLeft(), pos.getBottom(), pos.getWidth(), pos.getHeight(), radius);
                cb.fill();
                cb.setColorFill(fill);
                cb.roundRectangle(pos.getLeft() + 5, pos.getBottom(), pos.getWidth() - 5, pos.getHeight(), radius);
                cb.fill();
            } else {
                cb.setColorFill(fill);
                cb.roundRectangle(pos.getLeft(), pos.getBottom(), pos.getWidth(), pos.getHeight(), radius);
                cb.fill();
                if (accent != null) {
                    cb.setColorFill(accent);
                    cb.roundRectangle(pos.getLeft(), pos.getBottom(), pos.getWidth(), 4.5f, 2f);
                    cb.fill();
                }
            }
            cb.restoreState();
        };
    }

    /** A row of tiles: big number on top, small caption underneath. items[i] = {value, caption}. */
    static PdfPTable tiles(String[][] items, boolean dark) {
        int n = items.length;
        float[] w = new float[n * 2 - 1];
        for (int i = 0; i < n; i++) { w[2 * i] = 1f; if (i < n - 1) w[2 * i + 1] = 0.07f; }
        PdfPTable t = table(w.length, w);
        t.setSpacingBefore(4);
        t.setSpacingAfter(6);
        t.setKeepTogether(true);
        for (int i = 0; i < n; i++) {
            String v = items[i][0];
            PdfPCell c = new PdfPCell();
            c.setBorder(Rectangle.NO_BORDER);
            c.setPaddingTop(10); c.setPaddingBottom(11); c.setPaddingLeft(dark ? 12 : 16); c.setPaddingRight(8);
            c.addElement(para(v, mont(v.length() > 13 ? 12.5f : 16f, dark ? WHITE : NAVY), 21, 1));
            c.addElement(para(items[i][1], body(9, dark ? PALE : GREY), 11, 0));
            Color accent = i % 2 == 0 ? GREEN : SKY;
            c.setCellEvent(rounded(dark ? NAVY : ICE, 8, accent, !dark));
            t.addCell(c);
            if (i < n - 1) t.addCell(gap());
        }
        return t;
    }
}
