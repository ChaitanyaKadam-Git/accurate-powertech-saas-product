package com.saas.quote;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One known hour-meter value of a contract, in time order: the dispatch record, a site reading, or the return record.
 * site is true only for readings taken at the customer's site. On a meter replacement, meter is the new meter's first
 * value and oldMeterFinal the last value of the meter that was removed.
 */
public record MeterPoint(Long readingId, LocalDateTime at, BigDecimal meter, boolean site, boolean meterChange, BigDecimal oldMeterFinal) {
    /** Hours run since the point before this one. */
    public BigDecimal hoursSince(MeterPoint previous) {
        return (meterChange ? oldMeterFinal : meter).subtract(previous.meter());
    }
}
