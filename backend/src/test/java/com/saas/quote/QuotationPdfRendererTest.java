package com.saas.quote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Builds a sample solar and a sample genset quotation and writes them to target/ so the design can be checked by eye:
 * target/sample-quotation-solar.pdf and target/sample-quotation-genset.pdf. Run: mvn -q test -Dtest=QuotationPdfRendererTest
 */
class QuotationPdfRendererTest {

    private QuotationPdfRenderer renderer() {
        QuotationPdfRenderer r = new QuotationPdfRenderer(mock(StorageService.class));   // no stored images: bundled default photos are used
        ReflectionTestUtils.setField(r, "tagline", "First in Trust");
        ReflectionTestUtils.setField(r, "closingLine", "Integrity, Consistency, and Long-term Vision");
        ReflectionTestUtils.setField(r, "thankYouPage", true);
        ReflectionTestUtils.setField(r, "generationEnabled", true);
        ReflectionTestUtils.setField(r, "yieldKwhPerKwp", 1450d);
        ReflectionTestUtils.setField(r, "emissionKgPerKwh", 0.71d);
        ReflectionTestUtils.setField(r, "treeKgPerYear", 21d);
        return r;
    }

    private AppUser company() {
        AppUser u = new AppUser();
        u.setCompanyName("Accurate Powertech India Pvt. Ltd.");
        u.setAddress("Rohan Tower, 4, 5, 6, Opp. Mega Mart, Old Mumbai - Pune Hwy, Phugewadi, Dapodi, Pimpri-Chinchwad, Maharashtra 411012");
        u.setSignatoryName("Parikshit Dravid");
        u.setSignatoryTitle("Sr. Sales Manager");
        u.setSignatoryPhone("+91 99224 11485");
        u.setSignatoryEmail("p.dravid@accuratesolar.in");
        return u;
    }

    private QuoteSection section(int pos, String kind, String title, String style, String content) {
        QuoteSection s = new QuoteSection();
        s.setPosition(pos); s.setKind(kind); s.setTitle(title); s.setStyle(style); s.setContent(content);
        return s;
    }

    private QuoteItem item(int sno, String eq, String spec, String make, String uom, String qty, String price) {
        QuoteItem i = new QuoteItem();
        i.setSno(sno); i.setEquipment(eq); i.setSpecification(spec); i.setMake(make); i.setUom(uom);
        i.setQty(new BigDecimal(qty)); i.setUnitPrice(new BigDecimal(price));
        return i;
    }

    private Quotation quote(String line, String capacity, String gst) {
        Quotation q = new Quotation();
        q.setBusinessLine(line);
        q.setRefNo("ASP/SOLAR/PROJ/25-26/QTN/473 R1");
        q.setClientName("M/s. Intact Automation Pvt. Ltd.");
        q.setClientAddress("Sr. No. 43, Shivshankar House, Off Xrbia Road, Near Dattawadi, Post Jambe, Tal. Mulshi, Pune - 411033");
        q.setContactPerson("Rajesh Singh");
        q.setPhone("+91 72765 00226");
        q.setProjectLocation("Mulshi, Pune, Maharashtra");
        q.setCapacityKw(new BigDecimal(capacity));
        q.setGstPercent(new BigDecimal(gst));
        q.setItems(List.of(
                item(1, "Solar Photovoltaic Module", "TOPCon 620 Wp+ SPV module", "Waaree", "Watt", "30000", "30"),
                item(2, "On-grid inverter", "30 kW, 3-phase", "Havells", "Nos.", "1", "95000"),
                item(3, "ACDB box", "As per string requirement, SPD protection, IP65", "Schneider / ABB / L&T", "Nos.", "1", "18000")));
        q.setSections(List.of(
                section(1, "TEXT", "Project's Brief", "PARAGRAPH", "The proposed project is a {capacity} kWp grid-tied rooftop solar PV project at {location}."),
                section(2, "TEXT", "Grid Connected Solar Power Plant - System Description", "PARAGRAPH",
                        "A PV grid-connected system consists of the PV array, the module mounting structure and the grid-tie inverter.\nThe grid-tie inverter converts DC power to AC and synchronises with the grid."),
                section(3, "TEXT", "Client's Scope", "BULLETS", "Water and electricity free of cost.\nClear and approachable installation roof area."),
                section(4, "TEXT", "Inclusions", "BULLETS", "Flush-mount 300 mm rail.\nN-type TOPCon modules.\nHavells 30 kW inverter.\nLiaison and net meter."),
                section(5, "BOM", "Major Bill of Material", "BULLETS", ""),
                section(6, "OFFER", "Commercial Offer", "BULLETS", ""),
                section(7, "TEXT", "Terms of Payments", "BULLETS",
                        "First milestone payment - 80%: advance along with confirmed signed work order.\nSecond milestone payment - 15%: against material readiness, before dispatch.\nThird milestone payment - 5%: on commissioning."),
                section(8, "TEXT", "Terms & Conditions", "TABLE",
                        "Price basis | The price includes GST.\nBank details | Kotak Mahindra Bank, A/C 2348017009, IFSC KKBK0001751\nQuotation validity | 7 days from the date of quotation.")));
        return q;
    }

    private void check(Quotation q, String file) throws Exception {
        byte[] pdf = renderer().build(q, company(), false);
        Path out = Path.of("target", file);
        Files.createDirectories(out.getParent());
        Files.write(out, pdf);
        assertTrue(pdf.length > 5_000 && new String(pdf, 0, 5).equals("%PDF-"), "not a PDF: " + file);
    }

    @Test void solarQuotation() throws Exception { check(quote("SOLAR", "30", "8.9"), "sample-quotation-solar.pdf"); }
    @Test void gensetQuotation() throws Exception { check(quote("GENSET", "62.5", "18"), "sample-quotation-genset.pdf"); }

    /** All the text of the PDF, pages joined, runs of white space collapsed. */
    private String text(Quotation q) throws Exception { return text(q, false); }

    private String text(Quotation q, boolean draft) throws Exception {
        PdfReader reader = new PdfReader(renderer().build(q, company(), draft));
        PdfTextExtractor ex = new PdfTextExtractor(reader);
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= reader.getNumberOfPages(); i++) sb.append(ex.getTextFromPage(i)).append(' ');
        return sb.toString().replaceAll("\\s+", " ");
    }

    @Test void onlyAnUnapprovedQuotationCarriesTheDraftMark() throws Exception {
        assertTrue(text(quote("SOLAR", "30", "8.9"), true).contains("DRAFT"), "draft mark");
        assertFalse(text(quote("SOLAR", "30", "8.9"), false).contains("DRAFT"), "no mark on the final PDF");
    }

    @Test void theBuiltInLetterIsPrintedWhenTheQuotationHasNoOwnText() throws Exception {
        String t = text(quote("SOLAR", "30", "8.9"));
        assertTrue(t.contains("Dear Sir, We thank you for showing your interest and giving us the opportunity to submit our proposal for developing a 30 kWp (DC) grid-tied rooftop solar system at Mulshi, Pune, Maharashtra. As desired,"), "solar letter");
        assertTrue(text(quote("GENSET", "62.5", "18")).contains("our offer for a 62.5 kVA diesel generator set for your requirement at Mulshi, Pune, Maharashtra. Please find enclosed"), "genset letter");
    }

    @Test void theQuotationsOwnLetterReplacesTheBuiltInOne() throws Exception {
        Quotation q = quote("SOLAR", "30", "8.9");
        q.setLetterText("Dear Madam,\n\nOur offer to {client} for {capacity} kWp at {location}.\n\nWe also offer 5 years of free service.\n\nWith regards,");
        String t = text(q);
        assertTrue(t.contains("Dear Madam, Our offer to M/s. Intact Automation Pvt. Ltd. for 30 kWp at Mulshi, Pune, Maharashtra. We also offer 5 years of free service. With regards, Parikshit Dravid"), "own letter, then the signature");
        assertFalse(t.contains("Dear Sir") || t.contains("Yours faithfully"), "nothing left of the built-in letter");
    }

    @Test void onlyChangedLetterTextIsStored() {
        assertNull(DefaultLetter.own(null, BusinessLine.SOLAR));
        assertNull(DefaultLetter.own("  \n ", BusinessLine.SOLAR));
        assertNull(DefaultLetter.own(DefaultLetter.of(BusinessLine.SOLAR).replace("\n", "\r\n") + "\n", BusinessLine.SOLAR));
        assertEquals("Dear Madam,\n\nHello", DefaultLetter.own("Dear Madam,\r\n\r\nHello\n", BusinessLine.SOLAR));
    }

    private Quotation rental() {
        Quotation q = quote("GENSET", "125", "18");
        q.setRental(true);
        q.setRentBasis("MONTH");
        q.setRentAmount(new BigDecimal("85000"));
        q.setRentalPeriod(6);
        q.setHoursIncluded(new BigDecimal("300"));
        q.setExtraHourRate(new BigDecimal("250"));
        q.setFuelBy("CUSTOMER");
        q.setDepositAmount(new BigDecimal("170000"));
        q.setRentalQuantity(2);
        q.setItems(List.of(item(1, "Transport to site and back", "Truck with crane", "", "Trip", "2", "12000")));
        return q;
    }

    @Test void rentalQuotationPrintsTermsAndNoProjectTotal() throws Exception {
        Quotation q = rental();
        check(q, "sample-quotation-genset-rental.pdf");
        String t = text(q);
        assertTrue(t.contains("GENSET RENTAL OFFER"), "cover wording");
        assertTrue(t.contains("Rental terms"), "terms heading");
        assertTrue(t.replace(",", "").contains("85000"), "rent amount");
        assertTrue(t.contains("per month"), "rent basis");
        assertTrue(t.contains("300"), "hours included");
        assertTrue(t.contains("Security deposit") && t.replace(",", "").contains("170000"), "deposit");
        assertTrue(t.contains("GST extra as applicable"), "tax note");
        assertTrue(t.contains("One-time charges"), "charges heading");
        assertFalse(t.contains("TOTAL PROJECT PRICE"), "no project total on a rental offer");
        assertFalse(t.contains("SUPPLY & COMMISSIONING OFFER"), "no sale wording on a rental offer");
    }

    @Test void rentalQuotationWithoutItemsOmitsCharges() throws Exception {
        Quotation q = rental();
        q.setItems(List.of());
        String t = text(q);
        assertTrue(t.contains("Rental terms"));
        assertFalse(t.contains("One-time charges"));
    }

    @Test void rentalTermsPrintEvenWithoutAnOfferSection() throws Exception {
        Quotation q = rental();
        q.setSections(q.getSections().stream().filter(x -> !"OFFER".equals(x.getKind())).toList());
        assertTrue(text(q).contains("Rental terms"));
    }

    @Test void saleGensetQuotationUnchanged() throws Exception {
        String t = text(quote("GENSET", "62.5", "18"));
        assertTrue(t.contains("SUPPLY & COMMISSIONING OFFER"));
        assertTrue(t.contains("TOTAL PROJECT PRICE"));
        assertFalse(t.contains("Rental terms"));
        assertFalse(t.contains("One-time charges"));
    }
}
