package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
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
    private final GensetRepo repo;
    private final ProductRepo products;
    private final AuditService audit;

    record Save(String code, String serialNo, String make, String model, BigDecimal kva, String phase, BigDecimal tankLitres,
                Integer yearOfManufacture, String location, Long productId, String notes, Boolean active) {}
    record StatusChange(String status) {}
    record Detail(GensetUnit genset, Object currentContract, List<Object> pastContracts) {}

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
        return new Detail(find(id, me), null, List.of());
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
        GensetUnit g = find(id, me);
        apply(g, in, me);
        audit.log(me, AppModule.FLEET, "EDIT", "Genset", g.getId(), describe(g));
        return repo.save(g);
    }

    @PostMapping("/{id}/status") @Requires(module = AppModule.FLEET, right = Right.EDIT)
    public GensetUnit status(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody StatusChange in) {
        GensetUnit g = find(id, me);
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
        GensetUnit g = find(id, me);
        if (!g.statusValue().manual()) throw conflict(g.getCode() + " is held by a rental contract and cannot be deleted.");
        audit.log(me, AppModule.FLEET, "DELETE", "Genset", g.getId(), describe(g));
        repo.delete(g);
    }

    // ------------------------------------------------------------------ helpers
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
