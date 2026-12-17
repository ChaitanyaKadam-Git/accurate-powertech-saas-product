package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/** Masters > Customers. Every company sees only its own customers; rights come from the CUSTOMERS module. */
@RestController @RequestMapping("/api/customers") @RequiredArgsConstructor @Transactional
public class CustomerController {
    private final CustomerRepo repo;
    private final AuditService audit;
    private final EnquiryRepo enquiries;
    private final RentalContractRepo rentals;
    private final QuotationRepo quotations;
    private final CustomerStatementService statements;
    private final CustomerStatementRenderer statementPdf;
    private final UserRepo users;

    static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    static final Pattern GSTIN = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");

    record Save(String code, String name, String contactPerson, String phone, String email, String gstin, String address, String city, String notes) {}

    /** The statement and rental contract forms use this list too, so their creators can read it without the CUSTOMERS module. */
    @GetMapping
    public List<Customer> list(@AuthenticationPrincipal AuthUser me) {
        if (!me.can(AppModule.CUSTOMERS, Right.VIEW) && !me.canAny(AppModule.QUOTATIONS, Right.CREATE, Right.EDIT)
                && !me.canAny(AppModule.RENTALS, Right.CREATE, Right.EDIT))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to view (" + AppModule.CUSTOMERS.label + ")");
        return repo.findByTenantIdOrderByNameAsc(me.tenantId());
    }

    @GetMapping("/{id}") @Requires(module = AppModule.CUSTOMERS, right = Right.VIEW)
    public Customer get(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return find(id, me); }

    @PostMapping @Requires(module = AppModule.CUSTOMERS, right = Right.CREATE)
    public Customer create(@AuthenticationPrincipal AuthUser me, @RequestBody Save in) {
        Customer c = new Customer();
        c.setTenantId(me.tenantId());
        c.setCreatedBy(me.userId());
        c.setCreatedAt(Instant.now());
        apply(c, in, me);
        Customer saved = repo.save(c);
        audit.log(me, AppModule.CUSTOMERS, "CREATE", "Customer", saved.getId(), saved.getCode() + " " + saved.getName());
        return saved;
    }

    @PutMapping("/{id}") @Requires(module = AppModule.CUSTOMERS, right = Right.EDIT)
    public Customer update(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Save in) {
        Customer c = find(id, me);
        String before = c.getName();
        apply(c, in, me);
        audit.log(me, AppModule.CUSTOMERS, "EDIT", "Customer", c.getId(), before.equals(c.getName()) ? c.getName() : before + " -> " + c.getName());
        return repo.save(c);
    }

    /** Statements keep their own copy of the client details, so deleting a customer never changes an existing statement. */
    @DeleteMapping("/{id}") @Requires(module = AppModule.CUSTOMERS, right = Right.DELETE)
    public void delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        Customer c = find(id, me);
        if (enquiries.existsByTenantIdAndCustomerId(me.tenantId(), c.getId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "\"" + c.getName() + "\" has enquiries. Delete or move those first.");
        if (rentals.existsByTenantIdAndCustomerId(me.tenantId(), c.getId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "\"" + c.getName() + "\" has rental contracts. Delete those first.");
        audit.log(me, AppModule.CUSTOMERS, "DELETE", "Customer", c.getId(), c.getName());
        repo.delete(c);
    }

    /** Statement of account: invoices, payments, credits and refunds, with a running balance. Default: this financial year to today. */
    @GetMapping("/{id}/statement") @Requires(module = AppModule.BILLING, right = Right.VIEW) @Transactional(readOnly = true)
    public CustomerStatementService.Statement statement(@AuthenticationPrincipal AuthUser me, @PathVariable Long id,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to) {
        return statements.statement(me, id, from, to);
    }

    @GetMapping("/{id}/statement/pdf") @Requires(module = AppModule.BILLING, right = Right.VIEW)
    public org.springframework.http.ResponseEntity<byte[]> statementPdf(@AuthenticationPrincipal AuthUser me, @PathVariable Long id,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "false") boolean inline) {
        if (!me.can(AppModule.PDF, inline ? Right.VIEW : Right.DOWNLOAD))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to " + (inline ? "view" : "download") + " (" + AppModule.PDF.label + ")");
        Customer c = statements.customer(me, id);
        CustomerStatementService.Statement s = statements.statement(me, id, from, to);
        AppUser company = users.findById(me.tenantId()).orElseThrow();
        if (!inline) audit.log(me, AppModule.PDF, "DOWNLOAD", "Customer", c.getId(), "Statement of account, " + c.getName() + ", " + s.from() + " to " + s.to());
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, (inline ? "inline" : "attachment") + "; filename=\"statement-" + c.getCode().replaceAll("[^A-Za-z0-9_-]", "_") + ".pdf\"")
                .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
                .body(statementPdf.render(company.getCompanyName(), company.getAddress(), c, s));
    }

    record StatementRef(Long id, String refNo, String businessLine, java.time.LocalDate quoteDate, java.math.BigDecimal total, Long enquiryId) {}
    record History(Customer customer, List<Long> enquiryIds, List<StatementRef> statements) {}

    /** Statements for this customer: those made for one of its enquiries, plus older ones with the same client name. */
    @GetMapping("/{id}/history") @Requires(module = AppModule.CUSTOMERS, right = Right.VIEW)
    public History history(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        Customer c = find(id, me);
        List<Long> eids = enquiries.findByTenantIdAndCustomerIdOrderByIdDesc(me.tenantId(), c.getId()).stream().map(Enquiry::getId).toList();
        java.util.Set<Long> idset = new java.util.HashSet<>(eids);
        List<StatementRef> st = (me.seesAllQuotations() ? quotations.findByOwnerIdOrderByIdDesc(me.tenantId())
                        : quotations.findByOwnerIdAndCreatedByOrderByIdDesc(me.tenantId(), me.userId())).stream()
                .filter(q -> c.getId().equals(q.getCustomerId()) || (q.getEnquiryId() != null && idset.contains(q.getEnquiryId()))
                        || (q.getCustomerId() == null && q.getEnquiryId() == null && q.getClientName() != null && q.getClientName().trim().equalsIgnoreCase(c.getName())))
                .map(q -> new StatementRef(q.getId(), q.getRefNo(), q.getBusinessLine(), q.getQuoteDate(), q.getTotal(), q.getEnquiryId())).toList();
        return new History(c, eids, st);
    }

    private Customer find(Long id, AuthUser me) {
        return repo.findByIdAndTenantId(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
    }

    private void apply(Customer c, Save in, AuthUser me) {
        String name = trim(in.name());
        if (name == null) throw bad("Customer name is required");
        String code = trim(in.code());
        if (code == null) code = c.getCode() != null ? c.getCode() : nextCode(me.tenantId());
        code = code.toUpperCase();
        if (!code.matches("[A-Z0-9][A-Z0-9/_-]{0,19}")) throw bad("Customer code: up to 20 letters, digits, - / _");
        String fc = code;
        repo.findFirstByTenantIdAndCodeIgnoreCase(me.tenantId(), code).filter(x -> !x.getId().equals(c.getId()))
                .ifPresent(x -> { throw new ResponseStatusException(HttpStatus.CONFLICT, "Customer code " + fc + " is already used by " + x.getName()); });
        repo.findFirstByTenantIdAndNameIgnoreCase(me.tenantId(), name).filter(x -> !x.getId().equals(c.getId()))
                .ifPresent(x -> { throw new ResponseStatusException(HttpStatus.CONFLICT, "A customer named \"" + name + "\" already exists"); });
        String phone = trim(in.phone());
        if (phone != null && !phone.matches("\\d{1,10}")) throw bad("Phone must be digits only, up to 10 digits");
        String email = trim(in.email());
        if (email != null && !EMAIL.matcher(email).matches()) throw bad("Enter a valid email address");
        String gstin = trim(in.gstin());
        if (gstin != null) { gstin = gstin.toUpperCase(); if (!GSTIN.matcher(gstin).matches()) throw bad("GSTIN must be 15 characters, for example 27ABCDE1234F1Z5"); }
        c.setCode(code);
        c.setName(name);
        c.setContactPerson(trim(in.contactPerson()));
        c.setPhone(phone);
        c.setEmail(email == null ? null : email.toLowerCase());
        c.setGstin(gstin);
        c.setAddress(trim(in.address()));
        c.setCity(trim(in.city()));
        c.setNotes(trim(in.notes()));
        c.setUpdatedAt(Instant.now());
    }

    /** CUST-0001 style: one more than the highest automatic code of the company. */
    private String nextCode(Long tenantId) {
        int max = 0;
        for (String k : repo.findAutoCodes(tenantId)) {
            try { max = Math.max(max, Integer.parseInt(k.substring(5).trim())); } catch (NumberFormatException ignored) { }
        }
        return "CUST-" + String.format("%04d", max + 1);
    }

    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
