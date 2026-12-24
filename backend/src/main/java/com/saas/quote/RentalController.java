package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Workspace > Rental contracts. Uses the RENTALS rights. Unlike quotations and enquiries there is no "own only" view:
 * whoever may view rentals sees every contract of the company, so yard and accounts staff can record dispatch, return and
 * deposit without a role that opens all sales data.
 */
@RestController @RequestMapping("/api/rentals") @RequiredArgsConstructor @Transactional
public class RentalController {
    static final int MAX_SIGNED_PAGES = 20;

    private final RentalContractRepo repo;
    private final RentalService service;
    private final RentalContractPhotoRepo photos;
    private final RentalDepositEntryRepo deposits;
    private final GensetRepo gensets;
    private final CustomerRepo customers;
    private final QuotationRepo quotations;
    private final EnquiryRepo enquiries;
    private final StorageService storage;
    private final AuditService audit;
    private final NumberingLock numbering;
    private final RentalHandoverService handovers;
    private final RentalReadingService readingService;
    private final RentalFuelEntryRepo fuelEntries;
    private final RentalBillService billService;
    private final InvoicePaymentService payments;

    record Save(Long customerId, Long enquiryId, Long quotationId, Long gensetId, String siteAddress, String siteContact, String sitePhone,
                LocalDate startDate, LocalDate expectedEndDate, String rentBasis, BigDecimal rentAmount, BigDecimal hoursIncluded,
                BigDecimal extraHourRate, String fuelBy, BigDecimal depositRequired, BigDecimal transportCharge, BigDecimal operatorCharge,
                LocalDate signedOn, String notes) {}
    record Swap(Long gensetId) {}
    record Opening(Long customerId, Long enquiryId, Long gensetId, String siteAddress, String siteContact, String sitePhone, LocalDate startDate,
                   LocalDate expectedEndDate, String rentBasis, BigDecimal rentAmount, BigDecimal hoursIncluded, BigDecimal extraHourRate,
                   String fuelBy, BigDecimal depositRequired, BigDecimal transportCharge, BigDecimal operatorCharge, LocalDate signedOn,
                   String notes, BigDecimal openingHourMeter, LocalDate billedUpTo, BigDecimal billedUpToMeter) {}
    record BillingStart(LocalDate billedUpTo, BigDecimal billedUpToMeter) {}
    record OperatorCharge(BigDecimal operatorCharge) {}
    record DepositSave(String type, BigDecimal amount, LocalDate date, String mode, String reference, String note, Long invoiceId) {}
    record Row(Long id, String refNo, String status, String statusLabel, Long customerId, String customerName, Long gensetId, String gensetCode,
               BigDecimal kva, LocalDate startDate, LocalDate expectedEndDate, String rentBasis, BigDecimal rentAmount, BigDecimal depositRequired,
               BigDecimal depositHeld) {}
    record Ref(Long id, String refNo) {}
    record Detail(RentalContract contract, Customer customer, GensetUnit genset, String statusLabel, BigDecimal depositHeld,
                  List<RentalDepositEntry> deposits, RentalHandoverService.View dispatch, RentalHandoverService.View returned, List<RentalContractPhoto> photos, Ref quotationRef,
                  Ref enquiryRef, List<String> actions, List<RentalReadingService.ReadingView> readings,
                  List<RentalFuelEntry> fuelEntries, List<RentalBillService.Row> bills) {}

    // ------------------------------------------------------------------ read
    @GetMapping @Requires(module = AppModule.RENTALS, right = Right.VIEW)
    public List<Row> list(@AuthenticationPrincipal AuthUser me, @RequestParam(required = false) String status, @RequestParam(required = false) String q) {
        RentalStatus st = status == null || status.isBlank() ? null : RentalStatus.of(status);
        if (status != null && !status.isBlank() && st == null) throw bad("Unknown status: " + status);
        Map<Long, Customer> cust = new HashMap<>();
        for (Customer c : customers.findByTenantIdOrderByNameAsc(me.tenantId())) cust.put(c.getId(), c);
        Map<Long, GensetUnit> fleet = new HashMap<>();
        for (GensetUnit g : gensets.findByTenantIdOrderByCodeAsc(me.tenantId())) fleet.put(g.getId(), g);
        String needle = q == null ? "" : q.trim().toLowerCase();
        List<Row> out = new ArrayList<>();
        for (RentalContract c : repo.findByTenantIdOrderByIdDesc(me.tenantId())) {
            if (st != null && c.statusValue() != st) continue;
            Customer cu = cust.get(c.getCustomerId());
            GensetUnit g = c.getGensetId() == null ? null : fleet.get(c.getGensetId());
            String hay = (c.getRefNo() + " " + (cu == null ? "" : cu.getName()) + " " + (g == null ? "" : g.getCode())).toLowerCase();
            if (!needle.isEmpty() && !hay.contains(needle)) continue;
            out.add(new Row(c.getId(), c.getRefNo(), c.getStatus(), c.statusValue().label, c.getCustomerId(), cu == null ? "" : cu.getName(),
                    c.getGensetId(), g == null ? null : g.getCode(), g == null ? null : g.getKva(), c.getStartDate(), c.getExpectedEndDate(),
                    c.getRentBasis(), c.getRentAmount(), c.getDepositRequired(), service.depositHeld(c.getId())));
        }
        return out;
    }

    /** Gensets that can be put on a contract now. Here so that rental staff need no right on the fleet register to pick one. */
    @GetMapping("/gensets") @Requires(module = AppModule.RENTALS, right = Right.VIEW)
    public List<GensetUnit> freeGensets(@AuthenticationPrincipal AuthUser me) {
        return gensets.findByTenantIdOrderByCodeAsc(me.tenantId()).stream().filter(g -> g.isActive() && g.statusValue() == GensetStatus.AVAILABLE).toList();
    }

    @GetMapping("/{id}") @Requires(module = AppModule.RENTALS, right = Right.VIEW)
    public Detail get(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return detail(service.find(id, me), me); }

    // ------------------------------------------------------------------ write
    @PostMapping @Requires(module = AppModule.RENTALS, right = Right.CREATE)
    public Detail create(@AuthenticationPrincipal AuthUser me, @RequestBody Save body) {
        numbering.lock(me.tenantId(), NumberingLock.RENTALS);      // also makes "one contract per genset quoted" safe against two creates at once
        Save in = body;
        Quotation q = null;
        if (in.quotationId() != null) {
            q = quotations.findByIdAndOwnerId(in.quotationId(), me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Quotation not found"));
            if (!q.isRental()) throw bad(q.getRefNo() + " is not a rental quotation");
            QuotationController.mustBeApproved(q);
            int allowed = q.getRentalQuantity() == null ? 1 : q.getRentalQuantity();
            long made = repo.findByTenantIdAndQuotationId(me.tenantId(), q.getId()).stream().filter(c -> c.statusValue() != RentalStatus.CANCELLED).count();
            if (made >= allowed) throw RentalService.conflict(q.getRefNo() + " quotes " + allowed + " genset(s) and already has " + made + " rental contract(s).");
            Long customerId = first(in.customerId(), q.getCustomerId());
            if (customerId == null && q.getClientName() != null)      // client typed by hand on the quotation: use the saved customer of that name
                customerId = customers.findFirstByTenantIdAndNameIgnoreCase(me.tenantId(), q.getClientName().trim()).map(Customer::getId).orElse(null);
            if (customerId == null) throw bad("\"" + q.getClientName() + "\" is not a saved customer. Open " + q.getRefNo()
                    + ", choose the customer under \"Select a saved customer\", save, then create the rental contract.");
            in = new Save(customerId, first(in.enquiryId(), q.getEnquiryId()), q.getId(), in.gensetId(),
                    first(in.siteAddress(), q.getProjectLocation()), first(in.siteContact(), q.getContactPerson()), first(in.sitePhone(), q.getPhone()),
                    in.startDate(), in.expectedEndDate(), first(in.rentBasis(), q.getRentBasis()), first(in.rentAmount(), q.getRentAmount()),
                    first(in.hoursIncluded(), q.getHoursIncluded()), first(in.extraHourRate(), q.getExtraHourRate()), first(in.fuelBy(), q.getFuelBy()),
                    first(in.depositRequired(), q.getDepositAmount()), in.transportCharge(), in.operatorCharge(), in.signedOn(), in.notes());
        }
        RentalContract c = new RentalContract();
        c.setTenantId(me.tenantId());
        c.setCreatedBy(me.userId());
        c.setOwnerId(me.userId());
        c.setCreatedAt(Instant.now());
        c.setQuotationId(q == null ? null : q.getId());
        applyParties(c, in, me);
        applyTerms(c, in);
        c.setGensetId(genset(in.gensetId(), me));
        c.setRefNo(nextRef(me.tenantId()));
        RentalContract saved = repo.save(c);
        audit.log(me, AppModule.RENTALS, "CREATE", "RentalContract", saved.getId(), saved.getRefNo() + (q == null ? "" : " from " + q.getRefNo()));
        return detail(saved, me);
    }

    /**
     * A rental that was already running when the company started using the software. Administrators only: it skips the
     * photo, signature and deposit rules, because the genset left the yard before there was anything to record them in.
     */
    @PostMapping("/opening") @Requires(module = AppModule.RENTALS, right = Right.CREATE)
    public Detail opening(@AuthenticationPrincipal AuthUser me, @RequestBody Opening in) {
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can enter a rental that is already running");
        if (in.gensetId() == null) throw bad("Choose the genset that is on rent");
        if (in.startDate() == null) throw bad("Start date is required");
        if (in.startDate().isAfter(LocalDate.now())) throw bad("Start date cannot be in the future for a rental that is already running");
        if (in.openingHourMeter() == null) throw bad("Hour meter when the genset went out is required");
        // rent and usage up to this day were billed by hand: billing here starts the day after, from this meter
        LocalDate upTo = in.billedUpTo() != null ? in.billedUpTo() : LocalDate.now().withDayOfMonth(1).minusDays(1);
        if (upTo.isBefore(in.startDate())) upTo = in.startDate();
        checkBillingStart(upTo, in.billedUpToMeter(), in.startDate(), in.openingHourMeter());
        Detail d = create(me, new Save(in.customerId(), in.enquiryId(), null, in.gensetId(), in.siteAddress(), in.siteContact(), in.sitePhone(),
                in.startDate(), in.expectedEndDate(), in.rentBasis(), in.rentAmount(), in.hoursIncluded(), in.extraHourRate(), in.fuelBy(),
                in.depositRequired(), in.transportCharge(), in.operatorCharge(), in.signedOn(), in.notes()));
        handovers.opening(me, d.contract(), in.openingHourMeter());
        RentalContract oc = service.lock(d.contract().getId(), me);
        oc.setBilledUpTo(upTo);
        oc.setBilledUpToMeter(in.billedUpToMeter());
        repo.saveAndFlush(oc);
        billService.ensure(oc);
        return detail(service.find(d.contract().getId(), me), me);
    }

    /** Terms can change until dispatch; afterwards only the expected end date, the site contact and the notes. */
    @PutMapping("/{id}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail update(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Save in) {
        RentalContract c = service.lock(id, me);
        RentalStatus st = c.statusValue();
        if (st == RentalStatus.CLOSED || st == RentalStatus.CANCELLED) throw RentalService.conflict("A " + st.label.toLowerCase() + " contract cannot be changed.");
        if (st.beforeDispatch()) {
            applyParties(c, in, me);
            applyTerms(c, in);
            if (st == RentalStatus.DRAFT) c.setGensetId(genset(in.gensetId(), me));   // once confirmed, the genset changes only by swap
        } else {
            if (in.expectedEndDate() != null && c.getStartDate() != null && in.expectedEndDate().isBefore(c.getStartDate())) throw bad("Expected end date is before the start date");
            c.setExpectedEndDate(in.expectedEndDate());
            c.setSiteContact(GensetController.trim(in.siteContact(), 255));
            c.setSitePhone(GensetController.trim(in.sitePhone(), 40));
            c.setNotes(GensetController.trim(in.notes(), 2000));
            if (in.signedOn() != null) c.setSignedOn(in.signedOn());     // a signed copy that arrives after an overridden dispatch
        }
        if (c.getSignedOn() != null && c.getSignedOn().isAfter(LocalDate.now().plusDays(1))) throw bad("Signed on date cannot be in the future");
        c.setUpdatedAt(Instant.now());
        audit.log(me, AppModule.RENTALS, "EDIT", "RentalContract", c.getId(), c.getRefNo());
        return detail(repo.save(c), me);
    }

    /** Where billing starts for a contract that was already running, or already billed by hand, before bills were made here. */
    @PutMapping("/{id}/billing-start") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail billingStart(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody BillingStart in) {
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can set where billing starts");
        RentalContract c = service.lock(id, me);
        RentalHandoverService.View out = handovers.view(c.getId(), RentalHandover.DISPATCH);
        if (out == null || !out.completed()) throw RentalService.conflict("Billing start can be set only after the genset has been dispatched.");
        if (service.hasFinalBill(c.getId())) throw RentalService.conflict("A bill of this contract is already finalised. Billing start can no longer change.");
        if (in.billedUpTo() == null) throw bad("Billed up to date is required");
        checkBillingStart(in.billedUpTo(), in.billedUpToMeter(), out.at() == null ? c.getStartDate() : out.at().toLocalDate(), out.hourMeter());
        c.setBilledUpTo(in.billedUpTo());
        c.setBilledUpToMeter(in.billedUpToMeter());
        c.setUpdatedAt(Instant.now());
        audit.log(me, AppModule.RENTALS, "BILLING_START", "RentalContract", c.getId(), c.getRefNo() + ": billed outside up to " + in.billedUpTo()
                + ", hour meter " + in.billedUpToMeter().toPlainString());
        repo.saveAndFlush(c);
        billService.ensure(c);
        return detail(c, me);
    }

    private static void checkBillingStart(LocalDate upTo, BigDecimal meter, LocalDate dispatched, BigDecimal dispatchMeter) {
        if (upTo.isAfter(LocalDate.now())) throw bad("Billed up to date cannot be in the future");
        if (dispatched != null && upTo.isBefore(dispatched)) throw bad("Billed up to date cannot be before the genset went out");
        if (meter == null) throw bad("Hour meter on the billed up to date is required");
        if (!GensetImportService.validMeter(meter)) throw bad("Hour meter on the billed up to date must be zero or more, with at most one decimal");
        if (dispatchMeter != null && meter.compareTo(dispatchMeter) < 0) throw bad("Hour meter on the billed up to date cannot be below the hour meter when the genset went out");
    }

    /** Phase 1 stored the operator charge without saying per month or per day; it can be put right until the first bill is final. */
    @PutMapping("/{id}/operator-charge") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail operatorCharge(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody OperatorCharge in) {
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can correct the operator charge after dispatch");
        RentalContract c = service.lock(id, me);
        if (service.hasFinalBill(c.getId())) throw RentalService.conflict("A bill of this contract is already finalised. The operator charge can no longer change.");
        if (in.operatorCharge() != null && (in.operatorCharge().signum() < 0 || in.operatorCharge().scale() > 2)) throw bad("Operator charge must be zero or more, with at most two decimals");
        BigDecimal old = c.getOperatorCharge();
        c.setOperatorCharge(in.operatorCharge());
        c.setUpdatedAt(Instant.now());
        audit.log(me, AppModule.RENTALS, "EDIT", "RentalContract", c.getId(), c.getRefNo() + ": operator charge " + old + " -> " + in.operatorCharge());
        return detail(repo.save(c), me);
    }

    @PostMapping("/{id}/confirm") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail confirm(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return detail(service.confirm(me, id), me); }

    @PostMapping("/{id}/swap") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail swap(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody Swap in) { return detail(service.swapGenset(me, id, in.gensetId()), me); }

    @PostMapping("/{id}/cancel") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail cancel(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return detail(service.cancel(me, id), me); }

    @PostMapping("/{id}/close") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail close(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) { return detail(service.close(me, id, billService::closeGuard), me); }

    @DeleteMapping("/{id}") @Requires(module = AppModule.RENTALS, right = Right.DELETE)
    public void delete(@AuthenticationPrincipal AuthUser me, @PathVariable Long id) {
        RentalContract c = service.lock(id, me);
        RentalStatus st = c.statusValue();
        if (st != RentalStatus.DRAFT && st != RentalStatus.CANCELLED) throw RentalService.conflict("Only a draft or cancelled contract can be deleted.");
        if (service.depositHeld(c.getId()).signum() != 0) throw RentalService.conflict("Deposit is still held on this contract. Refund it first.");
        for (RentalContractPhoto p : photos.findByContractIdOrderByIdAsc(c.getId())) { photos.delete(p); removeFile(p.getImageKey()); }
        deposits.deleteAll(deposits.findByContractIdOrderByIdAsc(c.getId()));
        service.discardHandovers(c.getId(), false);
        audit.log(me, AppModule.RENTALS, "DELETE", "RentalContract", c.getId(), c.getRefNo());
        repo.delete(c);
    }

    // ------------------------------------------------------------------ deposit
    static final Set<String> DEPOSIT_TYPES = Set.of(RentalDepositEntry.RECEIVED, RentalDepositEntry.ADJUSTED, RentalDepositEntry.REFUNDED);

    /** Entries are never edited: a wrong one is deleted by an administrator and entered again. */
    @PostMapping("/{id}/deposits") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail addDeposit(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestBody DepositSave in) {
        RentalContract c = service.lock(id, me);
        String type = in.type() == null ? "" : in.type().trim().toUpperCase();
        if (!DEPOSIT_TYPES.contains(type)) throw bad("Entry must be RECEIVED, ADJUSTED or REFUNDED");
        if (in.amount() == null || in.amount().signum() <= 0) throw bad("Amount must be more than zero");
        if (in.amount().scale() > 2) throw bad("Amount can have at most two decimals");
        LocalDate date = in.date() == null ? LocalDate.now() : in.date();
        if (date.isAfter(LocalDate.now().plusDays(1))) throw bad("Date cannot be in the future");
        RentalStatus st = c.statusValue();
        if (st == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        if (st == RentalStatus.CANCELLED && !RentalDepositEntry.REFUNDED.equals(type)) throw RentalService.conflict("A cancelled contract can only refund the deposit it holds.");
        if (in.invoiceId() != null && !RentalDepositEntry.ADJUSTED.equals(type)) throw bad("Only deposit that is kept (adjusted) can be set against an invoice");
        if (RentalDepositEntry.REFUNDED.equals(type) && !me.admin()) {
            List<String> open = billService.openItems(c);
            if (!open.isEmpty()) throw RentalService.conflict("Before the deposit is given back, settle what is still open on this contract: " + String.join("; ", open)
                    + ". Only an administrator can refund while these are open.");
        }
        if (!RentalDepositEntry.RECEIVED.equals(type)) {
            BigDecimal held = service.depositHeld(c.getId());
            if (in.amount().compareTo(held) > 0) throw RentalService.conflict("Only Rs. " + held.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + " of deposit is held on this contract.");
        }
        RentalDepositEntry e = new RentalDepositEntry();
        e.setContractId(c.getId()); e.setType(type); e.setAmount(in.amount()); e.setEntryDate(date);
        e.setMode(GensetController.trim(in.mode(), 40)); e.setReference(GensetController.trim(in.reference(), 255)); e.setNote(GensetController.trim(in.note(), 600));
        e.setUserId(me.userId()); e.setUserName(me.name()); e.setAt(Instant.now());
        deposits.saveAndFlush(e);
        String against = in.invoiceId() == null ? "" : " against " + quotations.findByIdAndOwnerId(payments.fromDeposit(me, c, e, in.invoiceId()).getQuotationId(), me.tenantId()).map(Quotation::getRefNo).orElse("invoice");
        audit.log(me, AppModule.RENTALS, "DEPOSIT", "RentalContract", c.getId(), c.getRefNo() + ": " + type.toLowerCase() + " Rs. " + in.amount().toPlainString() + against);
        return detail(c, me);
    }

    @DeleteMapping("/{id}/deposits/{entryId}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail deleteDeposit(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long entryId) {
        if (!me.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an administrator can delete a deposit entry");
        RentalContract c = service.lock(id, me);
        RentalDepositEntry e = deposits.findByIdAndContractId(entryId, c.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Deposit entry not found"));
        if (c.statusValue() == RentalStatus.CLOSED) throw RentalService.conflict("This contract is closed.");
        if (RentalDepositEntry.RECEIVED.equals(e.getType()) && service.depositHeld(c.getId()).compareTo(e.getAmount()) < 0)
            throw RentalService.conflict("Money was adjusted or refunded against this receipt. Delete those entries first.");
        payments.deleteForDeposit(e.getId());
        deposits.delete(e);
        deposits.flush();
        audit.log(me, AppModule.RENTALS, "DEPOSIT", "RentalContract", c.getId(), c.getRefNo() + ": deleted " + e.getType().toLowerCase() + " Rs. " + e.getAmount().toPlainString());
        return detail(c, me);
    }

    // ------------------------------------------------------------------ pages of the signed agreement
    @PostMapping(value = "/{id}/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE) @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail addPhoto(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @RequestParam("file") MultipartFile file) throws IOException {
        RentalContract c = service.find(id, me);
        if (photos.countByContractId(c.getId()) >= MAX_SIGNED_PAGES) throw bad("A contract can have at most " + MAX_SIGNED_PAGES + " pages of the signed copy");
        RentalContractPhoto p = new RentalContractPhoto();
        p.setContractId(c.getId());
        p.setImageKey(storage.save(me.tenantId(), file, 1600));
        p.setUserId(me.userId()); p.setUserName(me.name()); p.setAt(Instant.now());
        photos.save(p);
        audit.log(me, AppModule.RENTALS, "PHOTO", "RentalContract", c.getId(), c.getRefNo() + ": signed copy page added");
        return detail(c, me);
    }

    @DeleteMapping("/{id}/photos/{photoId}") @Requires(module = AppModule.RENTALS, right = Right.EDIT)
    public Detail deletePhoto(@AuthenticationPrincipal AuthUser me, @PathVariable Long id, @PathVariable Long photoId) {
        RentalContract c = service.find(id, me);
        RentalContractPhoto p = photos.findByIdAndContractId(photoId, c.getId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found"));
        photos.delete(p);
        removeFile(p.getImageKey());
        audit.log(me, AppModule.RENTALS, "PHOTO", "RentalContract", c.getId(), c.getRefNo() + ": signed copy page removed");
        return detail(c, me);
    }

    // ------------------------------------------------------------------ helpers
    Detail detail(RentalContract c, AuthUser me) {
        Customer cu = customers.findByIdAndTenantId(c.getCustomerId(), me.tenantId()).orElse(null);
        GensetUnit g = c.getGensetId() == null ? null : gensets.findByIdAndTenantId(c.getGensetId(), me.tenantId()).orElse(null);
        Ref qr = c.getQuotationId() == null ? null : quotations.findByIdAndOwnerId(c.getQuotationId(), me.tenantId()).map(x -> new Ref(x.getId(), x.getRefNo())).orElse(null);
        Ref er = c.getEnquiryId() == null ? null : enquiries.findByIdAndTenantId(c.getEnquiryId(), me.tenantId()).map(x -> new Ref(x.getId(), x.getRefNo())).orElse(null);
        return new Detail(c, cu, g, c.statusValue().label, service.depositHeld(c.getId()), deposits.findByContractIdOrderByIdAsc(c.getId()),
                handovers.view(c.getId(), RentalHandover.DISPATCH), handovers.view(c.getId(), RentalHandover.RETURN),
                photos.findByContractIdOrderByIdAsc(c.getId()), qr, er, actions(c), readingService.views(c),
                fuelEntries.findByContractIdOrderByEntryDateAscIdAsc(c.getId()),
                me.can(AppModule.BILLING, Right.VIEW) ? billService.list(me, null, c.getId()) : List.of());
    }

    /** What can be done to the contract in its current status (the screen shows exactly these buttons). */
    static List<String> actions(RentalContract c) {
        return switch (c.statusValue()) {
            case DRAFT -> List.of("CONFIRM", "CANCEL");
            case CONFIRMED -> List.of("SWAP", "CANCEL", "DISPATCH");
            case ON_RENT -> List.of("RETURN");
            case RETURNED -> List.of("CLOSE");
            default -> List.of();
        };
    }

    private void applyParties(RentalContract c, Save in, AuthUser me) {
        if (in.customerId() == null) throw bad("Customer is required");
        Customer cu = customers.findByIdAndTenantId(in.customerId(), me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found"));
        c.setCustomerId(cu.getId());
        if (in.enquiryId() == null) c.setEnquiryId(null);
        else {
            Enquiry e = enquiries.findByIdAndTenantId(in.enquiryId(), me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Enquiry not found"));
            if (!e.getCustomerId().equals(cu.getId())) throw bad("Enquiry " + e.getRefNo() + " belongs to another customer");
            c.setEnquiryId(e.getId());
        }
        c.setSiteAddress(GensetController.trim(in.siteAddress(), 600));
        c.setSiteContact(GensetController.trim(in.siteContact(), 255));
        c.setSitePhone(GensetController.trim(in.sitePhone(), 40));
        c.setNotes(GensetController.trim(in.notes(), 2000));
    }

    private static void applyTerms(RentalContract c, Save in) {
        String basis = in.rentBasis() == null || in.rentBasis().isBlank() ? "MONTH" : in.rentBasis().trim().toUpperCase();
        if (!QuotationController.RENT_BASES.contains(basis)) throw bad("Rent is charged per MONTH or per DAY");
        String fuel = in.fuelBy() == null || in.fuelBy().isBlank() ? "CUSTOMER" : in.fuelBy().trim().toUpperCase();
        if (!QuotationController.FUEL_BY.contains(fuel)) throw bad("Diesel is supplied by CUSTOMER or OWNER");
        if (in.rentAmount() == null || in.rentAmount().signum() <= 0) throw bad("Rent amount is required");
        BigDecimal deposit = in.depositRequired() == null ? BigDecimal.ZERO : in.depositRequired();
        for (BigDecimal v : new BigDecimal[]{deposit, in.hoursIncluded(), in.extraHourRate(), in.transportCharge(), in.operatorCharge()})
            if (v != null && v.signum() < 0) throw bad("Amounts and hours cannot be negative");
        if (in.startDate() != null && in.expectedEndDate() != null && in.expectedEndDate().isBefore(in.startDate())) throw bad("Expected end date is before the start date");
        c.setRentBasis(basis); c.setRentAmount(in.rentAmount()); c.setHoursIncluded(in.hoursIncluded()); c.setExtraHourRate(in.extraHourRate());
        c.setFuelBy(fuel); c.setDepositRequired(deposit); c.setTransportCharge(in.transportCharge()); c.setOperatorCharge(in.operatorCharge());
        c.setStartDate(in.startDate()); c.setExpectedEndDate(in.expectedEndDate()); c.setSignedOn(in.signedOn());
    }

    /** The genset picked on a draft: must be this company's and active. It is not held until the contract is confirmed. */
    private Long genset(Long gensetId, AuthUser me) {
        if (gensetId == null) return null;
        GensetUnit g = gensets.findByIdAndTenantId(gensetId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Genset not found"));
        if (!g.isActive()) throw bad(g.getCode() + " is inactive");
        return g.getId();
    }

    /** RNT/<year>/<n>: one more than the highest number used this year. The caller holds the numbering lock. */
    private String nextRef(Long tenantId) {
        String prefix = "RNT/" + LocalDate.now().getYear() + "/";
        int max = 0;
        for (String r : repo.findRefNos(tenantId, prefix + "%")) {
            try { max = Math.max(max, Integer.parseInt(r.substring(prefix.length()).trim())); } catch (NumberFormatException ignored) { }
        }
        return prefix + (max + 1);
    }

    private void removeFile(String key) {
        try { storage.delete(key); } catch (IOException | RuntimeException ignored) { }
    }

    private static <T> T first(T a, T b) { return a != null && !(a instanceof String s && s.isBlank()) ? a : b; }
    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
}
