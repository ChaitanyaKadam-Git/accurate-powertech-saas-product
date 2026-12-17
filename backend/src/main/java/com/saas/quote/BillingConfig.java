package com.saas.quote;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.time.Clock;

/** Rent billing runs on the calendar: the clock is a bean so the rules can be tested on any date, and the daily job needs scheduling. */
@Configuration @EnableScheduling
public class BillingConfig {
    @Bean public Clock clock() { return Clock.systemDefaultZone(); }
}
