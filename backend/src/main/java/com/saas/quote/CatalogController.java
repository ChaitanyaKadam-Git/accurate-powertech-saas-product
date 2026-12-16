package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.*;

/** Items used in earlier statements (latest version of each equipment name), used to auto-fill new rows. */
@RestController @RequestMapping("/api/catalog") @RequiredArgsConstructor
public class CatalogController {
    private final QuoteItemRepo items;

    record Entry(String equipment, String specification, String make, String uom, BigDecimal unitPrice, String imageKey) {}

    /** Helper for the quotation builder, so it needs the same right as opening quotations. */
    @GetMapping @Transactional(readOnly = true) @Requires(module = AppModule.QUOTATIONS, right = Right.VIEW)
    public List<Entry> catalog(@AuthenticationPrincipal AuthUser me) {
        Map<String, Entry> m = new LinkedHashMap<>();
        List<QuoteItem> all = items.findByQuotationOwnerIdOrderByIdDesc(me.tenantId(), PageRequest.of(0, 3000));
        if (me.seesAllQuotations()) {
            for (QuoteItem i : all) add(m, i, true);
        } else {
            // "Own only": the person's own items first, with their prices. Equipment used by colleagues is still offered
            // for auto-fill (name, specification, make, unit), but without the price that colleague quoted.
            for (QuoteItem i : items.findByQuotationOwnerIdAndQuotationCreatedByOrderByIdDesc(me.tenantId(), me.userId(), PageRequest.of(0, 3000))) add(m, i, true);
            for (QuoteItem i : all) add(m, i, false);
        }
        return new ArrayList<>(m.values());
    }

    private static void add(Map<String, Entry> m, QuoteItem i, boolean withPrice) {
        if (i.getEquipment() == null || i.getEquipment().isBlank()) return;
        m.putIfAbsent(i.getEquipment().trim().toLowerCase(),
                new Entry(i.getEquipment().trim(), i.getSpecification(), i.getMake(), i.getUom(), withPrice ? i.getUnitPrice() : null, i.getImageKey()));
    }
}
