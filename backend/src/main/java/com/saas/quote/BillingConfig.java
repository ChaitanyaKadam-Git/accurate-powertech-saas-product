package com.saas.quote;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.time.Clock;

/** Rent billing runs on the calendar: the clock is a bean so the rules can be tested on any date, and the daily job needs scheduling. */
@Configuration @EnableScheduling
public class BillingConfig {
    /** Bills, due dates and handover times follow the Indian calendar even where the server runs on UTC (a plain Docker JVM does). */
    public static final String ZONE = "Asia/Kolkata";

    @Bean public Clock clock() { return Clock.system(java.time.ZoneId.of(ZONE)); }
}
