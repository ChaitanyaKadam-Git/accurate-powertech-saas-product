package com.saas.quote;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every morning: the draft bills that became due overnight appear on their own, for every company. */
@Component @RequiredArgsConstructor @Slf4j
public class RentBillJob {
    private final RentalBillService bills;

    @Scheduled(cron = "0 0 6 * * *", zone = BillingConfig.ZONE)
    public void prepareDraftBills() {
        for (Long tenantId : bills.tenantsWithRentals()) {
            try {
                int n = bills.prepare(tenantId, null);
                if (n > 0) log.info("Rent bills: {} draft(s) prepared for company {}", n, tenantId);
            } catch (RuntimeException e) {
                log.error("Rent bills: preparing drafts failed for company {}", tenantId, e);     // one company's trouble does not stop the others
            }
        }
    }
}
