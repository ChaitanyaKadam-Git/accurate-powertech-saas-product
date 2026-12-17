package com.saas.quote;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * One document number at a time per company. "Highest number + 1" is only safe when nobody else is reading the highest
 * number in the same moment, so the caller takes this lock first; PostgreSQL releases it when the transaction ends.
 * The unique indexes of V11 are the safety net behind it.
 */
@Component @RequiredArgsConstructor
public class NumberingLock {
    public static final int STATEMENTS = 1, ENQUIRIES = 2, RENTALS = 3, BILLS = 4;
    private final JdbcTemplate jdbc;

    /** Must be called inside a transaction. Taking it twice in one transaction is harmless. */
    public void lock(Long tenantId, int series) {
        jdbc.query("select pg_advisory_xact_lock(?)", rs -> null, tenantId * 8 + series);
    }
}
