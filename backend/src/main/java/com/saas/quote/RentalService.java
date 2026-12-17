package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * The rules that tie a rental contract to its genset. This is the only code that sets a genset to Reserved or On rent, or
 * releases it, so the fleet register can never disagree with the contracts.
 */
@Service @RequiredArgsConstructor @Transactional
public class RentalService {
    private final RentalContractRepo contracts;
    private final GensetRepo gensets;
    private final RentalDepositEntryRepo deposits;
    private final RentalHandoverRepo handovers;
    private final RentalHandoverPhotoRepo handoverPhotos;
    private final StorageService storage;
    private final AuditService audit;
    private final jakarta.persistence.EntityManager em;

    /**
     * The contract for a change: its row is locked until the transaction ends and its state is read after the lock is held,
     * so two requests on one contract go one after the other and the second sees what the first did.
     */
    public RentalContract lock(Long id, AuthUser me) {
        RentalContract c = contracts.lock(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rental contract not found"));
        em.refresh(c);
        return c;
    }

    /** True once a bill of the contract is finalised: from then on its billing basis is frozen. */
    public boolean hasFinalBill(Long contractId) {
        Long n = em.createQuery("select count(b) from RentalBill b where b.contractId = :c and b.status = 'FINAL'", Long.class).setParameter("c", contractId).getSingleResult();
        return n != null && n > 0;
    }

    public RentalContract find(Long id, AuthUser me) {
        return contracts.findByIdAndTenantId(id, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rental contract not found"));
    }

    /** DRAFT -> CONFIRMED: the chosen genset must be free; it becomes Reserved for this contract. */
    public RentalContract confirm(AuthUser me, Long contractId) {
        RentalContract c = lock(contractId, me);
        if (c.statusValue() != RentalStatus.DRAFT) throw conflict("Only a draft contract can be confirmed. This one is " + c.statusValue().label.toLowerCase() + ".");
        if (c.getGensetId() == null) throw conflict("Choose the genset for this contract before confirming it.");
        GensetUnit g = reserve(me, c.getGensetId());
        c.setStatus(RentalStatus.CONFIRMED.name());
        c.setUpdatedAt(Instant.now());
        save(c);
        audit.log(me, AppModule.RENTALS, "CONFIRM", "RentalContract", c.getId(), c.getRefNo() + ": " + g.getCode() + " reserved");
        return c;
    }

    /** A confirmed contract takes another free genset; the first one is released. */
    public RentalContract swapGenset(AuthUser me, Long contractId, Long gensetId) {
        RentalContract c = lock(contractId, me);
        if (c.statusValue() != RentalStatus.CONFIRMED) throw conflict("The genset can be swapped only on a confirmed contract that has not been dispatched.");
        if (gensetId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose the genset to swap to");
        if (gensetId.equals(c.getGensetId())) throw conflict("This genset is already reserved for this contract.");
        GensetUnit old = gensets.lock(c.getGensetId(), me.tenantId()).orElse(null);
        GensetUnit g = reserve(me, gensetId);
        if (old != null) release(old, GensetStatus.AVAILABLE, null);
        c.setGensetId(g.getId());
        c.setUpdatedAt(Instant.now());
        contracts.flush();                       // the old reservation leaves the unique index before the new one enters
        save(c);
        audit.log(me, AppModule.RENTALS, "SWAP", "RentalContract", c.getId(), c.getRefNo() + ": " + (old == null ? "?" : old.getCode()) + " -> " + g.getCode());
        return c;
    }

    /** DRAFT or CONFIRMED -> CANCELLED; a reserved genset becomes Available again. */
    public RentalContract cancel(AuthUser me, Long contractId) {
        RentalContract c = lock(contractId, me);
        RentalStatus st = c.statusValue();
        if (!st.beforeDispatch()) throw conflict("A contract can be cancelled only before dispatch. This one is " + st.label.toLowerCase() + ".");
        if (st == RentalStatus.CONFIRMED && c.getGensetId() != null)
            gensets.lock(c.getGensetId(), me.tenantId()).ifPresent(g -> release(g, GensetStatus.AVAILABLE, null));
        discardHandovers(c.getId(), true);          // a dispatch that was only drafted goes with the contract
        c.setStatus(RentalStatus.CANCELLED.name());
        c.setUpdatedAt(Instant.now());
        save(c);
        audit.log(me, AppModule.RENTALS, "CANCEL", "RentalContract", c.getId(), c.getRefNo());
        return c;
    }

    /** RETURNED -> CLOSED, once no deposit is held any more. */
    /** billsSettled is the billing side's own check (every bill final); it runs after the rules of the contract itself. */
    public RentalContract close(AuthUser me, Long contractId, java.util.function.Consumer<RentalContract> billsSettled) {
        RentalContract c = lock(contractId, me);
        if (c.statusValue() != RentalStatus.RETURNED) throw conflict("A contract can be closed only after the genset has been returned.");
        BigDecimal held = depositHeld(c.getId());
        if (held.signum() != 0) throw conflict("Rs. " + held.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                + " of deposit is still held. Adjust or refund it before closing the contract.");
        billsSettled.accept(c);
        c.setStatus(RentalStatus.CLOSED.name());
        c.setUpdatedAt(Instant.now());
        save(c);
        audit.log(me, AppModule.RENTALS, "CLOSE", "RentalContract", c.getId(), c.getRefNo());
        return c;
    }

    /** Deposit money still held on the contract: received, less what was kept (adjusted) and what was given back. */
    public BigDecimal depositHeld(Long contractId) {
        BigDecimal held = BigDecimal.ZERO;
        for (RentalDepositEntry e : deposits.findByContractIdOrderByIdAsc(contractId))
            held = RentalDepositEntry.RECEIVED.equals(e.getType()) ? held.add(e.getAmount()) : held.subtract(e.getAmount());
        return held;
    }

    /** Removes the dispatch / return records of a contract with their photos; draftsOnly keeps the completed ones. */
    void discardHandovers(Long contractId, boolean draftsOnly) {
        for (RentalHandover h : handovers.findByContractId(contractId)) {
            if (draftsOnly && h.isCompleted()) continue;
            for (RentalHandoverPhoto p : handoverPhotos.findByHandoverIdOrderByIdAsc(h.getId())) {
                handoverPhotos.delete(p);
                try { storage.delete(p.getImageKey()); } catch (java.io.IOException | RuntimeException ignored) { }
            }
            handovers.delete(h);
        }
        handovers.flush();
    }

    // ------------------------------------------------------------------ genset
    /** Locks the genset row, checks it is free and marks it Reserved. Two people asking at once wait for each other here. */
    private GensetUnit reserve(AuthUser me, Long gensetId) {
        GensetUnit g = gensets.lock(gensetId, me.tenantId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Genset not found"));
        if (!g.isActive()) throw conflict(g.getCode() + " is inactive and cannot be given on rent.");
        if (g.statusValue() != GensetStatus.AVAILABLE)
            throw conflict(g.statusValue().manual() ? g.getCode() + " is " + g.statusValue().label.toLowerCase() + ". Only an available genset can be reserved."
                    : "This genset is already reserved for another contract.");
        g.setStatus(GensetStatus.RESERVED.name());
        g.setUpdatedAt(Instant.now());
        return gensets.save(g);
    }

    void release(GensetUnit g, GensetStatus to, String location) {
        g.setStatus(to.name());
        if (location != null || to != GensetStatus.AVAILABLE) g.setLocation(location);
        g.setUpdatedAt(Instant.now());
        gensets.save(g);
    }

    /** Writes the contract now, so the one-open-contract-per-genset index speaks here and not at commit. */
    private void save(RentalContract c) {
        try { contracts.saveAndFlush(c); }
        catch (DataIntegrityViolationException e) { throw conflict("This genset is already reserved for another contract."); }
    }

    static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }
}
