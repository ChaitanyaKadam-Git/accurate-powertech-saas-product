package com.saas.quote;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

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
        byte[] pdf = renderer().build(q, company());
        Path out = Path.of("target", file);
        Files.createDirectories(out.getParent());
        Files.write(out, pdf);
        assertTrue(pdf.length > 5_000 && new String(pdf, 0, 5).equals("%PDF-"), "not a PDF: " + file);
    }

    @Test void solarQuotation() throws Exception { check(quote("SOLAR", "30", "8.9"), "sample-quotation-solar.pdf"); }
    @Test void gensetQuotation() throws Exception { check(quote("GENSET", "62.5", "18"), "sample-quotation-genset.pdf"); }
}
