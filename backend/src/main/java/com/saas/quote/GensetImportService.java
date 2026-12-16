package com.saas.quote;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.util.*;

/** Reads a fleet sheet (Excel or CSV) into checked rows. Saving is done by GensetController. */
@Service
public class GensetImportService {
    public static final int MAX_ROWS = 2000;
    public static final List<String> HEADERS = List.of("Code", "Serial number", "Make", "Model", "kVA", "Phase", "Tank litres", "Year",
            "Hour meter", "Location", "Notes");

    /** One row of the file: cleaned values to save and what is wrong with it. */
    public record Row(int row, String code, String serialNo, String make, String model, BigDecimal kva, String phase, BigDecimal tankLitres,
                      Integer year, BigDecimal hourMeter, String location, String notes, List<String> errors) {}

    public List<Row> read(MultipartFile f) {
        List<List<String>> grid = Sheets.grid(f);
        Map<String, Integer> col = new HashMap<>();
        List<String> head = grid.get(0);
        for (int i = 0; i < head.size(); i++) col.put(UserImportService.norm(head.get(i)), i);
        if (!col.containsKey(UserImportService.norm("Code")) || !col.containsKey(UserImportService.norm("kVA")))
            throw bad("Columns \"Code\" and \"kVA\" are needed. Download the template and use its header row.");
        List<Row> out = new ArrayList<>();
        for (int r = 1; r < grid.size(); r++) {
            List<String> c = grid.get(r);
            if (c.stream().allMatch(x -> x == null || x.isBlank())) continue;
            out.add(check(r + 1, c, col));
            if (out.size() > MAX_ROWS) throw bad("A file can have at most " + MAX_ROWS + " gensets. Split it and import in parts.");
        }
        if (out.isEmpty()) throw bad("No genset rows found under the header row");
        return out;
    }

    private Row check(int rowNo, List<String> c, Map<String, Integer> col) {
        List<String> e = new ArrayList<>();
        String code = cell(c, col, "Code", 60);
        if (code == null) e.add("Code is required");
        BigDecimal kva = number(UserImportService.get(c, col, "kVA"), "kVA", e);
        if (kva == null && e.stream().noneMatch(x -> x.startsWith("kVA"))) e.add("kVA is required");
        else if (kva != null && kva.signum() <= 0) e.add("kVA must be more than zero");
        else if (kva != null && kva.compareTo(MAX_KVA) > 0) { e.add("kVA is too large"); kva = null; }
        String phaseText = UserImportService.get(c, col, "Phase");
        String phase = phaseText == null || phaseText.isBlank() ? null : phase(phaseText);     // empty: Three for a new genset, unchanged for an existing one
        if (phase == null && phaseText != null && !phaseText.isBlank()) e.add("Phase must be Single or Three");
        BigDecimal tank = number(UserImportService.get(c, col, "Tank litres"), "Tank litres", e);
        if (tank != null && tank.signum() < 0) e.add("Tank litres cannot be negative");
        else if (tank != null && tank.compareTo(MAX_TANK) > 0) { e.add("Tank litres is too large"); tank = null; }
        BigDecimal yearNo = number(UserImportService.get(c, col, "Year"), "Year", e);
        Integer year = null;
        if (yearNo != null) {
            if (yearNo.stripTrailingZeros().scale() > 0 || yearNo.intValue() < 1950 || yearNo.intValue() > Year.now().getValue() + 1) e.add("Year is not valid");
            else year = yearNo.intValue();
        }
        BigDecimal meter = number(UserImportService.get(c, col, "Hour meter"), "Hour meter", e);
        if (meter != null && !validMeter(meter)) e.add("Hour meter must be zero or more, with at most one decimal");
        return new Row(rowNo, code, cell(c, col, "Serial number", 120), cell(c, col, "Make", 255), cell(c, col, "Model", 255), kva,
                phase, tank, year, meter, cell(c, col, "Location", 255), cell(c, col, "Notes", 2000), e);
    }

    static final BigDecimal MAX_KVA = new BigDecimal("100000"), MAX_TANK = new BigDecimal("1000000");

    /** An hour-meter reading: never negative, one decimal place at most. */
    static boolean validMeter(BigDecimal v) {
        return v != null && v.signum() >= 0 && v.stripTrailingZeros().scale() <= 1 && v.compareTo(new BigDecimal("9999999")) <= 0;
    }

    private static String cell(List<String> c, Map<String, Integer> col, String h, int max) { return GensetController.trim(UserImportService.get(c, col, h), max); }

    private static BigDecimal number(String text, String name, List<String> e) {
        String t = text == null ? "" : text.replaceAll("[,\\s]", "");
        if (t.isEmpty()) return null;
        try { return new BigDecimal(t); } catch (NumberFormatException x) { e.add(name + " \"" + text + "\" is not a number"); return null; }
    }

    /** Single / Three (or 1 / 3, "1 phase", "3-phase"); empty means Three. Null when not recognised. */
    static String phase(String s) {
        String v = s == null ? "" : s.trim().toLowerCase().replaceAll("[^a-z0-9]", "").replace("phase", "").replace("ph", "");
        if (v.isEmpty() || v.equals("three") || v.equals("3")) return "THREE";
        if (v.equals("single") || v.equals("1") || v.equals("one")) return "SINGLE";
        return null;
    }

    public byte[] templateXlsx() throws IOException {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("Gensets");
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont(); f.setBold(true); bold.setFont(f);
            org.apache.poi.ss.usermodel.Row h = sh.createRow(0);
            for (int i = 0; i < HEADERS.size(); i++) { Cell c = h.createCell(i); c.setCellValue(HEADERS.get(i)); c.setCellStyle(bold); sh.setColumnWidth(i, 4500); }
            String[][] ex = {
                {"DG-001", "KOEL-77881", "Kirloskar", "KG1-125WS", "125", "Three", "180", "2023", "1540.5", "Main yard", ""},
                {"DG-002", "CUM-55120", "Cummins", "C62.5D5", "62.5", "Three", "120", "2022", "3210", "Main yard", "New battery fitted"}};
            for (int r = 0; r < ex.length; r++) {
                org.apache.poi.ss.usermodel.Row row = sh.createRow(r + 1);
                for (int i = 0; i < ex[r].length; i++) row.createCell(i).setCellValue(ex[r][i]);
            }
            Sheet help = wb.createSheet("Instructions");
            String[] lines = {
                "Code and kVA are mandatory. All other columns are optional. Delete the example rows before uploading.",
                "Do not rename or reorder the header row.",
                "Code is your asset number. A row whose code already exists updates that genset; a new code adds a genset.",
                "Phase: Single or Three (empty means Three).",
                "Hour meter: the latest reading, for example 1540.5.",
                "Import never changes a genset's status. New gensets start as Available."};
            for (int i = 0; i < lines.length; i++) help.createRow(i).createCell(0).setCellValue(lines[i]);
            help.setColumnWidth(0, 30000);
            wb.write(bo);
            return bo.toByteArray();
        }
    }

    public byte[] templateCsv() {
        return (String.join(",", HEADERS) + "\r\n"
                + "DG-001,KOEL-77881,Kirloskar,KG1-125WS,125,Three,180,2023,1540.5,Main yard,\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
