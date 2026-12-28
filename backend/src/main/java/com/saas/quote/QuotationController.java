package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController @RequestMapping("/api/quotations") @RequiredArgsConstructor @Transactional
public class QuotationController {
    private final QuotationRepo repo;
    private final PdfService pdf;
    private final StorageService storage;
    private final UserRepo users;
    private final AuditService audit;
    private final EnquiryController enquiries;
    private final CustomerRepo customers;
    private final DocTemplateService docTemplates;
    private final DocTemplateRepo templateRepo;
    private final NumberingLock numbering;
    private final DocNumbering docNumbering;
    private final InvoicePaymentService payments;

    record Summary(Long id, String docType, Long sourceId, String businessLine, Long enquiryId, Long customerId, String customerCode, String refNo, String clientName, String projectLocation, LocalDate quoteDate, BigDecimal total, String createdBy, boolean rental, Long rentalBillId,
                   BigDecimal settled, BigDecimal balance, String payStatus, ApprovalStatus approvalStatus, Instant submittedAt, String submittedByName, Instant sentAt) {}
    /** submittedAt: the submission the approver has on the screen; a newer one must be read first. */
    record Decision(Instant submittedAt, String reason) {}

    /** Quotations this person may see: everything in the company, or only their own, depending on the role. */
    @GetMapping @Requires(module = AppModule.QUOTATIONS, right = Right.VIEW)
    public List<Summary> list(@AuthenticationPrincipal AuthUser me) {
        Map<Long, String> codes = new HashMap<>();
        for (Customer c : customers.findByTenantIdOrderByNameAsc(me.tenantId())) codes.put(c.getId(), c.getCode());
        Map<Long, String> names = new HashMap<>();
        for (AppUser u : users.findByTenantIdOrderByIdDesc(me.tenantId())) names.put(u.getId(), u.displayName());
        LocalDate from = duesFrom(me.tenantId());
        List<Quotation> rows = me.seesAllQuotations() ? repo.findByOwnerIdOrderByIdDesc(me.tenantId())
                : repo.findByOwnerIdAndCreatedByOrderByIdDesc(me.tenantId(), me.userId());
        Map<Long, InvoicePaymentService.Money> money = payments.moneyOf(me.tenantId(), rows.stream().filter(q -> DocType.of(q.getDocType()) == DocType.INVOICE && tracked(q, from)).toList());
        return rows.stream()
                .map(q -> new Summary(q.getId(), q.getDocType(), q.getSourceId(), q.getBusinessLine(), q.getEnquiryId(), q.getCustomerId(), codes.get(q.getCustomerId()), q.getRefNo(), q.getClientName(), q.getProjectLocation(), q.getQuoteDate(), q.getTotal(),
                        q.getCreatedBy() == null ? "" : names.getOrDefault(q.getCreatedBy(), ""), q.isRental(), q.getRentalBillId(),
                        money.containsKey(q.getId()) ? money.get(q.getId()).settled() : null, money.containsKey(q.getId()) ? money.get(q.getId()).balance() : null,
                        money.containsKey(q.getId()) ? money.get(q.getId()).status() : null,
                        q.getApprovalStatus(), q.getSubmittedAt(), q.getSubmittedByName(), q.getSentAt()))
                .toList();
    }

    /** Default PDF sections for a brand-new statement (not saved). */
    /** Sections for a new document: from the chosen template, else the default template of that type and line. */
    @GetMapping("/template") @Requires(module = AppModule.QUOTATIONS, right = Right.CREATE)
    public List<QuoteSection> template(@AuthenticationPrincipal AuthUser me, @RequestParam(defaultValue = "SOLAR") String line,
                                       @RequestParam(defaultValue = "QUOTATION") String type, @RequestParam(required = false) Long templateId) {
        return docTemplates.sectionsOf(templateFor(me, templateId, DocType.of(type), BusinessLine.of(line)));
    }

    private DocTemplate templateFor(AuthUser me, Long templateId, DocType type, BusinessLine line) {
        if (templateId != null) return templateRepo.findByIdAndTenantId(templateId, me.tenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid template"));
        return docTemplates.defaultFor(me.tenantId(), type, line);
    }

    @GetMapping("/{id}") @Requires(module = AppModule.QUOTATIONS, right = Right.VIEW)
    public Quotation get(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return withMoney(own(id, me)); }

    /** A tax invoice is read together with what has been settled on it. */
    private Quotation withMoney(Quotation q) {
        if (q.getId() != null && DocType.of(q.getDocType()) == DocType.INVOICE && tracked(q, duesFrom(q.getOwnerId()))) {
            InvoicePaymentService.Money m = payments.money(q);
            q.setSettled(m.settled()); q.setBalance(m.balance()); q.setPayStatus(m.status());
        }
        return q;
    }

    /** Invoices dated before the dues-from date were settled outside the software: they carry no pay status. */
    private static boolean tracked(Quotation q, LocalDate from) { return from == null || q.getQuoteDate() == null || !q.getQuoteDate().isBefore(from); }
    private LocalDate duesFrom(Long tenantId) { return users.findById(tenantId).map(AppUser::getDuesFromDate).orElse(null); }

    /** Once money is recorded against an invoice it stays an invoice, and its total cannot fall below what was settled. */
    private void settledGuard(Quotation q, BigDecimal settledBefore) {
        if (settledBefore == null) return;
        if (DocType.of(q.getDocType()) != DocType.INVOICE)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payments are recorded against this invoice. It cannot become another kind of document.");
        if (q.getTotal().setScale(2, java.math.RoundingMode.HALF_UP).compareTo(settledBefore) < 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Rs. " + settledBefore.toPlainString() + " is already settled on this invoice. Its total cannot be less.");
    }

    /** ?submit=true also sends the quotation for approval, in the same step. Without it the quotation is a draft. */
    @PostMapping @Requires(module = AppModule.QUOTATIONS, right = Right.CREATE)
    public Quotation create(@AuthenticationPrincipal AuthUser me, @RequestBody Quotation in, @RequestParam(defaultValue = "false") boolean submit) {
        Long tid = me.tenantId();
        validate(in);
        assertRefFree(tid, in.getRefNo(), null);
        Quotation q = new Quotation();
        q.setOwnerId(tid);
        q.setCreatedBy(me.userId());
        apply(q, in, tid);
        q.setEnquiryId(in.getEnquiryId() == null ? null : enquiries.find(in.getEnquiryId(), me).getId());
        q.setCustomerId(customerFor(in, q, me));
        if (q.getSections().isEmpty()) fillDefaults(q, tid);
        if (blank(q.getRefNo())) q.setRefNo(nextRef(tid, DocType.of(q.getDocType())));
        toDraft(q);
        Quotation saved = repo.save(q);
        if (saved.getEnquiryId() != null) enquiries.statementCreated(me, saved.getEnquiryId(), saved);
        audit.log(me, AppModule.QUOTATIONS, "CREATE", "Quotation", saved.getId(), saved.getRefNo() + " for " + saved.getClientName());
        if (submit) submit(saved, me, false);
        return saved;
    }

    /** A saved change always needs approval again, whatever the status was. ?submit=true sends it for approval in the same step. */
    @PutMapping("/{id}") @Requires(module = AppModule.QUOTATIONS, right = Right.EDIT)
    public Quotation update(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Quotation in, @RequestParam(defaultValue = "false") boolean submit) {
        validate(in);
        repo.lockByIdAndOwnerId(id, me.tenantId());      // a payment being recorded at this moment waits, and is seen below
        Quotation q = own(id, me);
        notRentInvoice(q);
        BigDecimal settledBefore = DocType.of(q.getDocType()) == DocType.INVOICE && payments.hasPayments(q.getId()) ? payments.money(q).settled() : null;
        String ref = q.getRefNo();
        assertRefFree(me.tenantId(), in.getRefNo(), q.getId());   // before apply(): the next query would flush the new number
        apply(q, in, me.tenantId());
        if (in.getEnquiryId() != null && !in.getEnquiryId().equals(q.getEnquiryId())) q.setEnquiryId(enquiries.find(in.getEnquiryId(), me).getId());
        else if (in.getEnquiryId() == null) q.setEnquiryId(null);
        q.setCustomerId(customerFor(in, q, me));
        if (blank(q.getRefNo())) q.setRefNo(blank(ref) ? nextRef(me.tenantId(), DocType.of(q.getDocType())) : ref);   // an empty field never wipes the number
        settledGuard(q, settledBefore);
        boolean again = q.getSubmittedAt() != null;
        toDraft(q);
        Quotation saved = repo.save(q);
        audit.log(me, AppModule.QUOTATIONS, "EDIT", "Quotation", saved.getId(), saved.getRefNo() + " for " + saved.getClientName());
        if (submit) submit(saved, me, again);
        return withMoney(saved);
    }

    @PostMapping("/{id}/clone") @Requires(module = AppModule.QUOTATIONS, right = Right.CREATE)
    public Quotation clone(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        Quotation src = own(id, me);
        notRentInvoice(src);
        validateItems(src);     // a statement saved before this rule may still hold a negative price: it is not copied into a new one
        Quotation c = new Quotation();
        c.setOwnerId(me.tenantId());
        c.setCreatedBy(me.userId());
        apply(c, src, me.tenantId());
        c.setEnquiryId(src.getEnquiryId());
        c.setCustomerId(src.getCustomerId());
        c.setRefNo(nextRef(me.tenantId(), DocType.of(c.getDocType())));
        c.setQuoteDate(LocalDate.now());
        toDraft(c);
        Quotation saved = repo.save(c);
        audit.log(me, AppModule.QUOTATIONS, "CREATE", "Quotation", saved.getId(), "Duplicated from " + src.getRefNo());
        return saved;
    }

    /**
     * Proforma invoice or tax invoice made from a quotation (or a proforma): same customer, enquiry, line, items and GST, the
     * default template of the new type, its own number (PI/..., INV/...) and today's date.
     */
    @PostMapping("/{id}/convert") @Requires(module = AppModule.QUOTATIONS, right = Right.CREATE)
    public Quotation convert(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestParam String type) {
        Quotation src = own(id, me);
        notRentInvoice(src);
        if (src.isRental()) throw new ResponseStatusException(HttpStatus.CONFLICT, "A rental quotation becomes a rental contract, not an invoice");
        DocType to = DocType.of(type);
        if (to == DocType.QUOTATION) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose proforma or invoice");
        if (DocType.of(src.getDocType()) == DocType.INVOICE) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tax invoice cannot be converted again");
        mustBeApproved(src);
        Quotation c = new Quotation();
        c.setOwnerId(me.tenantId());
        c.setCreatedBy(me.userId());
        apply(c, src, me.tenantId());
        c.setEnquiryId(src.getEnquiryId());
        c.setCustomerId(src.getCustomerId());
        c.setDocType(to.name());
        c.setSourceId(src.getId());
        c.setQuoteDate(LocalDate.now());
        DocTemplate t = docTemplates.defaultFor(me.tenantId(), to, BusinessLine.of(src.getBusinessLine()));
        c.setTemplateId(t.getId());
        c.setPdfTitle(t.getPdfTitle());
        c.setShowCover(t.isShowCover());
        c.setShowLetter(t.isShowLetter());
        c.setShowItemPrices(true);
        c.getSections().clear();
        for (QuoteSection s : docTemplates.sectionsOf(t)) { s.setQuotation(c); c.getSections().add(s); }
        if (c.getPoNo() == null && src.getEnquiryId() != null) c.setPoNo(enquiries.find(src.getEnquiryId(), me).getOrderNo());
        c.setRefNo(nextRef(me.tenantId(), to));
        Quotation saved = repo.save(c);
        audit.log(me, AppModule.QUOTATIONS, "CREATE", "Quotation", saved.getId(), to.label + " " + saved.getRefNo() + " from " + src.getRefNo());
        if (saved.getEnquiryId() != null) enquiries.documentCreated(me, saved.getEnquiryId(), saved, to.label + " " + saved.getRefNo() + " created from " + src.getRefNo());
        return saved;
    }

    @DeleteMapping("/{id}") @Requires(module = AppModule.QUOTATIONS, right = Right.DELETE)
    public void delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        repo.lockByIdAndOwnerId(id, me.tenantId());
        Quotation q = own(id, me);
        notRentInvoice(q);
        if (payments.hasPayments(q.getId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Payments are recorded against " + q.getRefNo() + ". An administrator must delete the payments before the invoice can be deleted.");
        audit.log(me, AppModule.QUOTATIONS, "DELETE", "Quotation", q.getId(), q.getRefNo() + " for " + q.getClientName());
        repo.delete(q);
    }

    /** ?inline=true opens it in the browser (preview, needs PDF "view"); otherwise it is a download (needs PDF "download"). */
    @GetMapping("/{id}/pdf") @Requires(module = AppModule.PDF, right = Right.VIEW)
    public ResponseEntity<byte[]> pdf(@AuthenticationPrincipal AuthUser me, @PathVariable Long id,
                                      @RequestParam(defaultValue = "false") boolean inline) {
        if (!inline && !me.can(AppModule.PDF, Right.DOWNLOAD))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have permission to download (" + AppModule.PDF.label + ")");
        Quotation q = own(id, me);
        if (!inline) mustBeApproved(q);      // the preview of an unapproved quotation carries a DRAFT mark instead
        String name = (blank(q.getRefNo()) ? "quotation" : q.getRefNo()).replaceAll("[^A-Za-z0-9_-]", "_");
        if (!inline) audit.log(me, AppModule.PDF, "DOWNLOAD", "Quotation", q.getId(), q.getRefNo());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, (inline ? "inline" : "attachment") + "; filename=\"" + name + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf.build(q, me.tenantId()));
    }

    // ------------------------------------------------------------------ approval
    /** Approves a quotation that is waiting. It can then be downloaded and sent to the customer. */
    @PostMapping("/{id}/approve") @Requires(module = AppModule.QUOTATIONS, right = Right.APPROVE)
    public Quotation approve(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody(required = false) Decision in) {
        Quotation q = waiting(id, me, in);
        approved(q, me);
        return q;
    }

    /** Returns a waiting quotation to the person who made it, with the reason. */
    @PostMapping("/{id}/send-back") @Requires(module = AppModule.QUOTATIONS, right = Right.APPROVE)
    public Quotation sendBack(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Decision in) {
        if (blank(in.reason())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the reason for sending it back");
        String reason = in.reason().trim();
        if (reason.length() > 1000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The reason can have at most 1000 characters");
        Quotation q = waiting(id, me, in);
        q.setApprovalStatus(ApprovalStatus.SENT_BACK);
        q.setDecidedAt(now()); q.setDecidedByName(me.name()); q.setDecisionNote(reason);
        audit.log(me, AppModule.QUOTATIONS, "SEND_BACK", "Quotation", q.getId(), q.getRefNo() + ": " + reason);
        enquiries.approvalEvent(me, q, "SENT_BACK", q.getRefNo() + " sent back: " + reason, null);
        return q;
    }

    /** Records that the approved quotation went to the customer: its enquiry moves to "Quotation sent". */
    @PostMapping("/{id}/sent") @Requires(module = AppModule.QUOTATIONS, right = Right.EDIT)
    public Quotation markSent(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        repo.lockByIdAndOwnerId(id, me.tenantId());
        Quotation q = own(id, me);
        if (DocType.of(q.getDocType()) != DocType.QUOTATION) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only a quotation is marked as sent");
        mustBeApproved(q);
        if (q.getSentAt() != null) return q;
        q.setSentAt(now());
        audit.log(me, AppModule.QUOTATIONS, "SENT", "Quotation", q.getId(), q.getRefNo() + " sent to " + q.getClientName());
        enquiries.approvalEvent(me, q, "QUOTATION", q.getRefNo() + " sent to the customer", EnquiryStage.QUOTED);
        return q;
    }

    /** Sends a saved quotation for approval. Someone who may approve needs nobody else: theirs is approved at once. */
    private void submit(Quotation q, AuthUser me, boolean again) {
        if (DocType.of(q.getDocType()) != DocType.QUOTATION) return;
        if (blank(q.getClientName())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the client name before sending it for approval");
        if (q.getItems().isEmpty() && !q.isRental()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Add at least one item before sending it for approval");
        q.setSubmittedAt(now()); q.setSubmittedByName(me.name());
        if (me.can(AppModule.QUOTATIONS, Right.APPROVE)) { approved(q, me); return; }
        q.setApprovalStatus(ApprovalStatus.PENDING);
        String text = q.getRefNo() + " sent for approval" + (again ? " again" : "");
        audit.log(me, AppModule.QUOTATIONS, "SUBMIT", "Quotation", q.getId(), text);
        enquiries.approvalEvent(me, q, "APPROVAL", text, EnquiryStage.APPROVAL);
    }

    private void approved(Quotation q, AuthUser me) {
        q.setApprovalStatus(ApprovalStatus.APPROVED);
        q.setDecidedAt(now()); q.setDecidedByName(me.name()); q.setDecisionNote(null);
        audit.log(me, AppModule.QUOTATIONS, "APPROVE", "Quotation", q.getId(), q.getRefNo() + " approved");
        enquiries.approvalEvent(me, q, "APPROVAL", q.getRefNo() + " approved", EnquiryStage.APPROVAL);
    }

    /** A new or changed quotation starts at DRAFT: the old decision was about the old content. Submitted-at stays, to know it is not the first time. */
    private static void toDraft(Quotation q) {
        q.setApprovalStatus(DocType.of(q.getDocType()) == DocType.QUOTATION ? ApprovalStatus.DRAFT : null);
        q.setDecidedAt(null); q.setDecidedByName(null); q.setDecisionNote(null); q.setSentAt(null);
    }

    /** The quotation an approver decides on: it must still be waiting, and be the submission they looked at. */
    private Quotation waiting(Long id, AuthUser me, Decision in) {
        repo.lockByIdAndOwnerId(id, me.tenantId());      // the maker saving a change at this moment waits, or is seen below
        Quotation q = own(id, me);
        if (q.getApprovalStatus() != ApprovalStatus.PENDING)
            throw new ResponseStatusException(HttpStatus.CONFLICT, q.getRefNo() + " is not waiting for approval. Open it again to see its status.");
        if (in != null && in.submittedAt() != null && !in.submittedAt().equals(q.getSubmittedAt()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, q.getRefNo() + " was changed after you opened it. Open it again and check the new version.");
        return q;
    }

    static void mustBeApproved(Quotation q) {
        if (q.unapproved()) throw new ResponseStatusException(HttpStatus.CONFLICT, q.getRefNo() + " is not approved yet. It must be approved first.");
    }

    /** Whole milliseconds, so the time read back from the database or the screen is exactly the same. */
    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MILLIS); }

    /** Loads a statement of this company. People limited to their own quotations get a 404 for anyone else's. */
    private Quotation own(Long id, AuthUser me) {
        Quotation q = repo.findByIdAndOwnerId(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!me.seesAllQuotations() && !Objects.equals(q.getCreatedBy(), me.userId())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (q.getSections().isEmpty()) fillDefaults(q, me.tenantId());
        return q;
    }

    /** The customer of a statement: the enquiry's customer, else the one picked in the form (must be this company's). */
    private Long customerFor(Quotation in, Quotation q, AuthUser me) {
        if (q.getEnquiryId() != null) return enquiries.find(q.getEnquiryId(), me).getCustomerId();
        if (in.getCustomerId() == null) return null;
        return customers.findByIdAndTenantId(in.getCustomerId(), me.tenantId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a valid customer")).getId();
    }

    private void fillDefaults(Quotation q, Long uid) {
        DocTemplate t = q.getTemplateId() == null ? null : templateRepo.findByIdAndTenantId(q.getTemplateId(), uid).orElse(null);
        if (t == null) t = docTemplates.defaultFor(uid, DocType.of(q.getDocType()), BusinessLine.of(q.getBusinessLine()));
        for (QuoteSection s : docTemplates.sectionsOf(t)) { s.setQuotation(q); q.getSections().add(s); }
    }

    /** QTN/<year>/<n>: one more than the highest number used this year, so deleting a statement never repeats a number. */
    private String nextRef(Long uid, DocType type) { return docNumbering.nextRef(uid, type); }

    /** A tax invoice made from a rent bill mirrors that bill: it changes only when the bill is reopened. */
    private static void notRentInvoice(Quotation q) {
        if (q.getRentalBillId() != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This invoice was made from a rent bill. Change it through the bill (Rent billing), not here.");
    }

    /** A number typed into the form must not belong to another document of the company (id = the document being edited). */
    private void assertRefFree(Long uid, String refNo, Long id) {
        if (blank(refNo)) return;
        String ref = refNo.trim();
        numbering.lock(uid, NumberingLock.STATEMENTS);
        if (repo.findIdsByRefNo(uid, ref).stream().anyMatch(x -> !x.equals(id)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The number " + ref + " is already used by another document. Leave the field empty to get the next free number.");
    }
    /** Phone: digits only, at most 10. Capacity, GST, item quantities and item prices cannot be negative. */
    private static void validate(Quotation in) {
        String ph = in.getPhone();
        if (ph != null && !ph.isBlank() && !ph.matches("\\d{1,10}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phone must be digits only, up to 10 digits");
        if (in.getCapacityKw() != null && in.getCapacityKw().signum() < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Capacity cannot be negative");
        if (in.getGstPercent() != null && in.getGstPercent().signum() < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "GST cannot be negative");
        if (in.getLetterText() != null && in.getLetterText().length() > DefaultLetter.MAX_LENGTH)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The cover letter can have at most " + DefaultLetter.MAX_LENGTH + " characters");
        validateItems(in);
        if (in.isRental()) validateRental(in);
    }

    /** Quantity and unit price of an item cannot be negative, so its amount (qty x unit price) cannot be either. */
    private static void validateItems(Quotation in) {
        for (QuoteItem i : in.getItems() == null ? List.<QuoteItem>of() : in.getItems()) {
            String item = blank(i.getEquipment()) ? "an item" : "\"" + i.getEquipment().trim() + "\"";
            if (i.getQty() != null && i.getQty().signum() < 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Quantity of " + item + " cannot be negative");
            if (i.getUnitPrice() != null && i.getUnitPrice().signum() < 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unit price of " + item + " cannot be negative");
        }
    }

    static final Set<String> RENT_BASES = Set.of("MONTH", "DAY"), FUEL_BY = Set.of("CUSTOMER", "OWNER");

    /** Rental terms belong to a genset quotation only. Rent is required; the other terms may be left open. */
    private static void validateRental(Quotation in) {
        if (BusinessLine.of(in.getBusinessLine()) != BusinessLine.GENSET || DocType.of(in.getDocType()) != DocType.QUOTATION)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rental terms can only be put on a genset quotation");
        if (in.getRentAmount() == null || in.getRentAmount().signum() <= 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rent amount is required for a rental quotation");
        if (!blank(in.getRentBasis()) && !RENT_BASES.contains(in.getRentBasis().trim().toUpperCase()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rent is charged per MONTH or per DAY");
        if (!blank(in.getFuelBy()) && !FUEL_BY.contains(in.getFuelBy().trim().toUpperCase()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Diesel is supplied by CUSTOMER or OWNER");
        if (in.getRentalQuantity() != null && (in.getRentalQuantity() < 1 || in.getRentalQuantity() > 50))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Number of gensets must be 1 to 50");
        if (in.getRentalPeriod() != null && (in.getRentalPeriod() < 1 || in.getRentalPeriod() > 3650))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rental period is not valid");
        for (BigDecimal v : new BigDecimal[]{in.getHoursIncluded(), in.getExtraHourRate(), in.getDepositAmount()})
            if (v != null && v.signum() < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Hours, extra-hour rate and deposit cannot be negative");
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    /** Copies editable fields; items and sections are re-created and image keys are checked. */
    private void apply(Quotation t, Quotation in, Long uid) {
        t.setBusinessLine(BusinessLine.of(in.getBusinessLine()).name());
        t.setDocType(DocType.of(in.getDocType()).name());
        t.setTemplateId(in.getTemplateId() == null ? null : templateRepo.findByIdAndTenantId(in.getTemplateId(), uid).map(DocTemplate::getId).orElse(null));
        t.setPdfTitle(blank(in.getPdfTitle()) ? null : in.getPdfTitle().trim());
        t.setShowCover(in.isShowCover());
        t.setShowLetter(in.isShowLetter());
        t.setLetterText(DefaultLetter.own(in.getLetterText(), BusinessLine.of(in.getBusinessLine())));
        t.setPoNo(blank(in.getPoNo()) ? null : in.getPoNo().trim());
        t.setDueDate(in.getDueDate());
        t.setRefNo(blank(in.getRefNo()) ? null : in.getRefNo().trim());
        t.setQuoteDate(in.getQuoteDate() == null ? LocalDate.now() : in.getQuoteDate());
        t.setClientName(in.getClientName());
        t.setClientAddress(in.getClientAddress());
        t.setContactPerson(in.getContactPerson());
        t.setPhone(in.getPhone());
        t.setProjectLocation(in.getProjectLocation());
        t.setCapacityKw(in.getCapacityKw());
        t.setGstPercent(in.getGstPercent());
        t.setShowItemPrices(in.isShowItemPrices());
        t.setCoverImageKey(storage.own(uid, in.getCoverImageKey()));
        t.setSignatoryName(in.getSignatoryName());
        t.setSignatoryTitle(in.getSignatoryTitle());
        t.setSignatoryPhone(in.getSignatoryPhone());
        t.setSignatoryEmail(in.getSignatoryEmail());
        boolean rental = in.isRental();
        t.setRental(rental);
        t.setRentBasis(!rental ? null : blank(in.getRentBasis()) ? "MONTH" : in.getRentBasis().trim().toUpperCase());
        t.setRentAmount(rental ? in.getRentAmount() : null);
        t.setRentalPeriod(rental ? in.getRentalPeriod() : null);
        t.setHoursIncluded(rental ? in.getHoursIncluded() : null);
        t.setExtraHourRate(rental ? in.getExtraHourRate() : null);
        t.setFuelBy(!rental ? null : blank(in.getFuelBy()) ? "CUSTOMER" : in.getFuelBy().trim().toUpperCase());
        t.setDepositAmount(rental ? in.getDepositAmount() : null);
        t.setRentalQuantity(!rental ? null : in.getRentalQuantity() == null ? 1 : in.getRentalQuantity());

        t.getItems().clear();
        int n = 1;
        for (QuoteItem i : in.getItems() == null ? List.<QuoteItem>of() : in.getItems()) {
            QuoteItem x = new QuoteItem();
            x.setSno(n++);
            x.setEquipment(i.getEquipment());
            x.setSpecification(i.getSpecification());
            x.setMake(i.getMake());
            x.setUom(i.getUom());
            x.setQty(i.getQty());
            x.setUnitPrice(i.getUnitPrice());
            x.setImageKey(storage.own(uid, i.getImageKey()));
            x.setHsn(i.getHsn() == null || i.getHsn().isBlank() ? null : i.getHsn().trim());
            x.setQuotation(t);
            t.getItems().add(x);
        }

        t.getSections().clear();
        int p = 0;
        for (QuoteSection s : in.getSections() == null ? List.<QuoteSection>of() : in.getSections()) {
            QuoteSection x = new QuoteSection();
            x.setPosition(p++);
            x.setKind(s.getKind() != null && List.of("TEXT", "BOM", "OFFER").contains(s.getKind()) ? s.getKind() : "TEXT");
            x.setTitle(s.getTitle());
            x.setContent(s.getContent());
            x.setStyle(s.getStyle() != null && List.of("BULLETS", "PARAGRAPH", "TABLE").contains(s.getStyle()) ? s.getStyle() : "BULLETS");
            x.setVisible(s.isVisible());
            x.setImageColumns(Math.max(1, Math.min(3, s.getImageColumns())));
            for (String k : s.getImageKeys() == null ? List.<String>of() : s.getImageKeys()) {
                String ok = storage.own(uid, k);
                if (ok != null) x.getImageKeys().add(ok);
            }
            x.setQuotation(t);
            t.getSections().add(x);
        }
    }
}
