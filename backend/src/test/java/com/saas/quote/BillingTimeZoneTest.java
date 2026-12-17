package com.saas.quote;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.ZoneId;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Billing days are Indian calendar days, whatever time zone the server runs in. */
class BillingTimeZoneTest {
    @Test
    void billingClockKeepsIndianTime() {
        assertEquals(ZoneId.of("Asia/Kolkata"), new BillingConfig().clock().getZone());
    }

    @Test
    void dailyBillJobRunsAtSixInTheMorningIndianTime() throws Exception {
        Scheduled s = RentBillJob.class.getMethod("prepareDraftBills").getAnnotation(Scheduled.class);
        assertEquals("0 0 6 * * *", s.cron());
        assertEquals("Asia/Kolkata", s.zone());
    }
}
