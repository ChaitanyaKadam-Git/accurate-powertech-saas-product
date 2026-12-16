package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Year;
import java.util.*;

/**
 * Masters > Genset fleet: the individual gensets given on rent. Uses the FLEET rights. A person may move a genset between
 * Available, In service and Breakdown; Reserved and On rent belong to the rental contract that holds it.
 */
@RestController @RequestMapping("/api/gensets") @RequiredArgsConstructor @Transactional
public class GensetController {
    private final jakarta.persistence.EntityManager em;
    private final GensetRepo repo;
    private final ProductRepo products;
    private final AuditService audit;
    private final GensetImportService importer;
    private final RentalContractRepo rentals;
    private final CustomerRepo customers;

    record Save(String code, String serialNo, String make, String model, BigDecimal kva, String phase, BigDecimal tankLitres,
                Integer yearOfManufacture, String location, Long productId, String notes, Boolean active) {}
    record StatusChange(String status) {}
    record ContractRef(Long id, String refNo, String status, String statusLabel, String customerName, java.time.LocalDate startDate,
                       java.time.LocalDate expectedEndDate) {}
    record Detail(GensetUnit genset, ContractRef currentContract, List<ContractRef> pastContracts) {}

    @GetMapping @Requires(module = AppModule.FLEET, right = Right.VIEW)
    public List<GensetUnit> list(@AuthenticationPrincipal AuthUser me, @RequestParam(required = false) String status,
                                 @RequestParam(required = false) String q, @RequestParam(defaultValue = "true") boolean activeOnly) {
        GensetStatus st = status == null || status.isBlank() ? null : GensetStatus.of(status);
        if (status != null && !status.isBlank() && st == null) throw bad("Unknown status: " + status);
        String needle = q == null ? "" : q.trim().toLowerCase();
        return repo.findByTenantIdOrderByCodeAsc(me.tenantId()).stream()
                .filter(g -> !activeOnly || g.isActive())
                .filter(g -> st == null || g.statusValue() == st)
                .filter(g -> needle.isEmpty() || text(g).contains(needle)).toList();
    }

    @GetMapping("/counts") @Requires(module = AppModule.FLEET, right = Right.VIEW)
    public Map<String, Long> counts(@AuthenticationPrincipal AuthUser me) {
        Map<String, Long> by = new LinkedHashMap<>();
        for (GensetStatus s : GensetStatus.values()) by.put(s.name(), 0L);
        repo.findByTenantIdOrderByCodeAsc(me.tenantId()).stream().filter(GensetUnit::isActive).forEach(g -> by.merge(g.getStatus(), 1L, Long::sum));
        return by;
    }

    @GetMapping("/{id}") @Requires(module = AppModule.FLEET, right = Right.VIEW)
    public Detail one(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        GensetUnit g = find(id, me);
        if (!me.can(AppModule.RENTALS, Right.VIEW)) return new Detail(g, null, List.of());   // contracts are for people who may see rentals
        ContractRef current = null;
        List<ContractRef> past = new ArrayList<>();
        for (RentalContract c : rentals.findByTenantIdAndGensetIdOrderByIdDesc(me.tenantId(), g.getId())) {
            ContractRef ref = new ContractRef(c.getId(), c.getRefNo(), c.getStatus(), c.statusValue().label,
                    customers.findByIdAndTenantId(c.getCustomerId(), me.tenantId()).map(Customer::getName).orElse(""), c.getStartDate(), c.getExpectedEndDate());
            if (c.statusValue().holdsGenset() && current == null) current = ref; else past.add(ref);
        }
        return new Detail(g, current, past);
    }

    @PostMapping @Requires(module = AppModule.FLEET, right = Right.CREATE)
    public GensetUnit create(@AuthenticationPrincipal AuthUser me, @RequestBody Save in) {
        GensetUnit g = new GensetUnit();
        g.setTenantId(me.tenantId());
        g.setCreatedBy(me.userId());
        g.setCreatedAt(Instant.now());
        apply(g, in, me);
        GensetUnit saved = repo.save(g);
        audit.log(me, AppModule.FLEET, "CREATE", "Genset", saved.getId(), describe(saved));
        return saved;
    }

    /** Status and hour meter are not edited here: status has its own action, the meter is written by dispatch and return. */
    @PutMapping("/{id}") @Requires(module = AppModule.FLEET, right = Right.EDIT)
    public GensetUnit update(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Save in) {
        GensetUnit g = locked(id, me);
        apply(g, in, me);
        audit.log(me, AppModule.FLEET, "EDIT", "Genset", g.getId(), describe(g));
        return repo.save(g);
    }

    @PostMapping("/{id}/status") @Requires(module = AppModule.FLEET, right = Right.EDIT)
    public GensetUnit status(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody StatusChange in) {
        GensetUnit g = locked(id, me);
        GensetStatus to = GensetStatus.of(in.status());
        if (to == null) throw bad("Unknown status: " + in.status());
        GensetStatus from = g.statusValue();
        if (!from.manual())
            throw conflict(g.getCode() + " is " + from.label.toLowerCase() + " under a rental contract. Its status changes with the contract.");
        if (!to.manual()) throw conflict("\"" + to.label + "\" is set by a rental contract, not by hand.");
        g.setStatus(to.name());
        g.setUpdatedAt(Instant.now());
        audit.log(me, AppModule.FLEET, "STATUS", "Genset", g.getId(), g.getCode() + ": " + from.label + " -> " + to.label);
        return repo.save(g);
    }

    @DeleteMapping("/{id}") @Requires(module = AppModule.FLEET, right = Right.DELETE)
    public void delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        GensetUnit g = locked(id, me);
        if (!g.statusValue().manual()) throw conflict(g.getCode() + " is held by a rental contract and cannot be deleted.");
        if (rentals.existsByTenantIdAndGensetId(me.tenantId(), g.getId()))
            throw conflict(g.getCode() + " appears on rental contracts and cannot be deleted. Mark it inactive instead.");
        audit.log(me, AppModule.FLEET, "DELETE", "Genset", g.getId(), describe(g));
        repo.delete(g);
    }

    // ------------------------------------------------------------------ import from Excel / CSV
    record ImportRow(int row, String code, BigDecimal kva, String status, String reason) {}
    record ImportReport(boolean committed, int total, int newCount, int updateCount, int invalid, int created, int updated, List<ImportRow> rows) {}

    @GetMapping("/import/template") @Requires(module = AppModule.FLEET, right = Right.CREATE)
    public ResponseEntity<byte[]> template(@RequestParam(defaultValue = "xlsx") String format) throws IOException {
        boolean csv = "csv".equalsIgnoreCase(format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"genset-fleet-template." + (csv ? "csv" : "xlsx") + "\"")
                .contentType(csv ? MediaType.parseMediaType("text/csv") : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(csv ? importer.templateCsv() : importer.templateXlsx());
    }

    /**
     * commit=false: check only. commit=true: add the rows with a new code and update the rows whose code exists. A row with
     * anything wrong is skipped and reported. Status is never changed by an import; the hour meter only when the row has one.
     */
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @Requires(module = AppModule.FLEET, right = Right.CREATE)
    public ImportReport importFleet(@AuthenticationPrincipal AuthUser me, @RequestParam("file") MultipartFile file,
                                    @RequestParam(defaultValue = "false") boolean commit) {
        List<GensetImportService.Row> in = importer.read(file);
        Set<String> codes = new HashSet<>(), serials = new HashSet<>();
        List<ImportRow> out = new ArrayList<>();
        int news = 0, updates = 0, created = 0, updated = 0;
        for (GensetImportService.Row r : in) {
            List<String> errs = new ArrayList<>(r.errors());
            GensetUnit existing = null;
            if (r.code() != null) {
                if (!codes.add(r.code().toLowerCase())) errs.add("Same code appears earlier in the file");
                else existing = repo.findByTenantIdAndCodeIgnoreCase(me.tenantId(), r.code()).orElse(null);
            }
            if (existing != null && !me.can(AppModule.FLEET, Right.EDIT))
                errs.add(existing.getCode() + " already exists. Updating a genset needs the right to edit the fleet");
            if (r.serialNo() != null) {
                Long self = existing == null ? null : existing.getId();
                if (!serials.add(r.serialNo().toLowerCase())) errs.add("Serial number appears earlier in the file");
                else if (repo.findByTenantIdAndSerialNoIgnoreCase(me.tenantId(), r.serialNo()).filter(o -> !o.getId().equals(self)).isPresent())
                    errs.add("Serial number is already on another genset");
            }
            String status = !errs.isEmpty() ? "INVALID" : existing != null ? "UPDATE" : "NEW";
            if (status.equals("NEW")) news++;
            if (status.equals("UPDATE")) updates++;
            if (commit && errs.isEmpty()) {
                GensetUnit g = existing != null ? locked(existing.getId(), me) : new GensetUnit();
                if (existing == null) { g.setTenantId(me.tenantId()); g.setCreatedBy(me.userId()); g.setCreatedAt(Instant.now()); g.setPhase("THREE"); }
                // an empty cell or a missing column leaves what is stored; a genset held by a contract keeps its site and its meter
                boolean held = !g.statusValue().manual();
                g.setCode(r.code()); g.setKva(r.kva());
                if (r.serialNo() != null) g.setSerialNo(r.serialNo());
                if (r.make() != null) g.setMake(r.make());
                if (r.model() != null) g.setModel(r.model());
                if (r.phase() != null) g.setPhase(r.phase());
                if (r.tankLitres() != null) g.setTankLitres(r.tankLitres());
                if (r.year() != null) g.setYearOfManufacture(r.year());
                if (r.notes() != null) g.setNotes(r.notes());
                if (r.location() != null && !held) g.setLocation(r.location());
                if (r.hourMeter() != null && !held) g.setHourMeter(r.hourMeter());
                g.setUpdatedAt(Instant.now());
                repo.saveAndFlush(g);
                if (existing == null) created++; else updated++;
            }
            out.add(new ImportRow(r.row(), r.code(), r.kva(), status, errs.isEmpty() ? null : String.join("; ", errs)));
        }
        int invalid = in.size() - news - updates;
        if (commit) audit.log(me, AppModule.FLEET, "IMPORT", "Genset", null, file.getOriginalFilename() + ": " + created + " created, " + updated
                + " updated, " + invalid + " skipped");
        return new ImportReport(commit, in.size(), news, updates, invalid, created, updated, out);
    }

    // ------------------------------------------------------------------ helpers
    /** The genset for a change: row locked and read fresh, so an edit never writes over a reservation made a moment ago. */
    private GensetUnit locked(Long id, AuthUser me) {
        GensetUnit g = repo.lock(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Genset not found"));
        em.refresh(g);
        return g;
    }

    static final Set<String> PHASES = Set.of("SINGLE", "THREE");

    private void apply(GensetUnit g, Save in, AuthUser me) {
        String code = trim(in.code(), 60);
        if (code == null) throw bad("Asset code is required");
        repo.findByTenantIdAndCodeIgnoreCase(me.tenantId(), code).filter(o -> !o.getId().equals(g.getId()))
                .ifPresent(o -> { throw bad("Asset code " + o.getCode() + " is already used"); });
        String serial = trim(in.serialNo(), 120);
        if (serial != null) repo.findByTenantIdAndSerialNoIgnoreCase(me.tenantId(), serial).filter(o -> !o.getId().equals(g.getId()))
                .ifPresent(o -> { throw bad("Serial number " + serial + " is already on " + o.getCode()); });
        if (in.kva() == null || in.kva().signum() <= 0 || in.kva().compareTo(new BigDecimal("100000")) > 0) throw bad("kVA must be more than zero");
        String phase = in.phase() == null || in.phase().isBlank() ? "THREE" : in.phase().trim().toUpperCase();
        if (!PHASES.contains(phase)) throw bad("Phase must be SINGLE or THREE");
        if (in.tankLitres() != null && in.tankLitres().signum() < 0) throw bad("Tank litres cannot be negative");
        if (in.tankLitres() != null && in.tankLitres().compareTo(GensetImportService.MAX_TANK) > 0) throw bad("Tank litres is too large");
        if (in.yearOfManufacture() != null && (in.yearOfManufacture() < 1950 || in.yearOfManufacture() > Year.now().getValue() + 1))
            throw bad("Year of manufacture is not valid");
        if (in.productId() != null && products.findByIdAndTenantId(in.productId(), me.tenantId()).isEmpty()) throw bad("Product not found");
        g.setCode(code); g.setSerialNo(serial); g.setMake(trim(in.make(), 255)); g.setModel(trim(in.model(), 255));
        g.setKva(in.kva()); g.setPhase(phase); g.setTankLitres(in.tankLitres()); g.setYearOfManufacture(in.yearOfManufacture());
        g.setLocation(trim(in.location(), 255)); g.setProductId(in.productId()); g.setNotes(trim(in.notes(), 2000));
        if (in.active() != null) {
            if (!in.active() && !g.statusValue().manual()) throw conflict(code + " is held by a rental contract and cannot be made inactive.");
            g.setActive(in.active());
        }
        g.setUpdatedAt(Instant.now());
    }

    private GensetUnit find(Long id, AuthUser me) {
        return repo.findByIdAndTenantId(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Genset not found"));
    }

    private static String text(GensetUnit g) {
        return String.join(" ", g.getCode(), Objects.toString(g.getSerialNo(), ""), Objects.toString(g.getMake(), ""),
                Objects.toString(g.getModel(), ""), Objects.toString(g.getLocation(), ""), g.getKva().stripTrailingZeros().toPlainString()).toLowerCase();
    }

    static String describe(GensetUnit g) {
        return g.getCode() + " (" + g.getKva().stripTrailingZeros().toPlainString() + " kVA" + (g.getMake() == null ? "" : ", " + g.getMake()) + ")";
    }

    static String trim(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    private static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }
}
