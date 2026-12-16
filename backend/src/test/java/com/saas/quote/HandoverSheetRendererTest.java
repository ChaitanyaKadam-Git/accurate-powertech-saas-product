package com.saas.quote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The printable dispatch / return sheet. Also written to target/sample-handover-sheet.pdf to check by eye. */
class HandoverSheetRendererTest {

    @Test void sheetListsContractGensetAndChecklist() throws Exception {
        RentalContract c = new RentalContract();
        c.setRefNo("RNT/2026/7");
        c.setSiteAddress("Metro Hospital, Kothrud, Pune");
        c.setSiteContact("Mr. Kale");
        c.setRentBasis("MONTH");
        c.setRentAmount(new BigDecimal("85000"));
        Customer cu = new Customer();
        cu.setName("Metro Hospital");
        GensetUnit g = new GensetUnit();
        g.setCode("DG-010"); g.setSerialNo("SN-010"); g.setMake("Kirloskar"); g.setModel("KG1-62.5"); g.setKva(new BigDecimal("62.5"));
        RentalHandover h = new RentalHandover();
        h.setKind(RentalHandover.DISPATCH);
        h.setAt(LocalDateTime.of(2026, 12, 16, 10, 30));
        h.setHourMeter(new BigDecimal("1600.5"));
        h.setFuelPercent(80);
        h.setReceivedBy("Mr. Kale");
        h.setVehicleNo("MH12 AB 1234");
        List<HandoverChecklist.Line> lines = HandoverChecklist.ITEMS.stream().map(i -> new HandoverChecklist.Line(i, !i.startsWith("Battery"), i.startsWith("Battery") ? "Terminal loose" : null)).toList();

        byte[] pdf = new HandoverSheetRenderer().render("Accurate Powertech India Pvt. Ltd.", c, cu, g, h, lines);
        Files.createDirectories(Path.of("target"));
        Files.write(Path.of("target", "sample-handover-sheet.pdf"), pdf);
        assertTrue(new String(pdf, 0, 5).equals("%PDF-"));
        PdfReader reader = new PdfReader(pdf);
        assertEquals(1, reader.getNumberOfPages(), "the sheet is one page");
        String t = new PdfTextExtractor(reader).getTextFromPage(1).replaceAll("\\s+", " ");
        for (String want : List.of("DISPATCH", "RNT/2026/7", "Metro Hospital", "DG-010", "62.5 kVA", "Hour meter", "1600.5", "Fuel level", "80%",
                HandoverChecklist.ITEMS.get(0), HandoverChecklist.ITEMS.get(11), "Terminal loose", "Received by", "Mr. Kale", "MH12 AB 1234", "Signature"))
            assertTrue(t.contains(want), "missing on the sheet: " + want + " in: " + t);
    }

    @Test void checklistIsTheTwelveAgreedItems() {
        assertEquals(12, HandoverChecklist.ITEMS.size());
        assertEquals("Canopy and body", HandoverChecklist.ITEMS.get(0));
        assertEquals("Emergency stop", HandoverChecklist.ITEMS.get(11));
    }
}
