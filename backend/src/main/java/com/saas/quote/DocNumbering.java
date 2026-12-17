package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.time.LocalDate;

/** The running numbers of quotations, proformas and tax invoices (QTN/2026/7, PI/..., INV/...), one series per company, type and year. */
@Service @RequiredArgsConstructor
public class DocNumbering {
    private final QuotationRepo repo;
    private final VoidDocNumberRepo voided;
    private final NumberingLock numbering;

    /** Highest number in use plus one. Must be called inside the transaction that saves the document. */
    public String nextRef(Long tenantId, DocType type) {
        numbering.lock(tenantId, NumberingLock.STATEMENTS);   // two people saving at once must not both read the same highest number
        String prefix = type.prefix + "/" + LocalDate.now().getYear() + "/";
        int max = 0;
        for (String r : repo.findRefNos(tenantId, prefix + "%")) max = Math.max(max, number(r, prefix));
        for (String r : voided.findRefNos(tenantId, prefix + "%")) max = Math.max(max, number(r, prefix));
        return prefix + (max + 1);
    }

    /** Withdraws a number for good: the document is deleted, its number stays taken. */
    public void retire(Long tenantId, String refNo, String reason, String by) {
        if (refNo == null || refNo.isBlank()) return;
        VoidDocNumber v = new VoidDocNumber();
        v.setTenantId(tenantId); v.setRefNo(refNo.trim()); v.setReason(reason == null || reason.length() <= 600 ? reason : reason.substring(0, 600));
        v.setVoidedBy(by); v.setVoidedAt(Instant.now());
        voided.save(v);
    }

    private static int number(String ref, String prefix) {
        try { return Integer.parseInt(ref.substring(prefix.length()).trim()); } catch (NumberFormatException e) { return 0; }
    }
}
