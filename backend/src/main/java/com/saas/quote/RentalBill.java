package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * What one rental contract is charged for one period: rent ahead, running hours and diesel behind. A draft is worked out again
 * from the contract and the meter readings every time it is looked at; finalising freezes it and makes the tax invoice.
 */
@Entity @Getter @Setter
public class RentalBill {
    public static final String DRAFT = "DRAFT", FINAL = "FINAL";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Version private Long version;                              // a write from a stale copy fails instead of undoing a finalise
    @JsonIgnore @Column(nullable = false) private Long tenantId;
    @Column(nullable = false) private Long contractId;
    @Column(nullable = false) private LocalDate periodFrom, periodTo;       // the days this bill stands for
    private boolean finalBill;                                              // made at return: usage of the last days, no rent ahead
    @Column(nullable = false, length = 10) private String status = DRAFT;
    private LocalDate usageFrom, usageTo;                                   // the days whose running hours and diesel are on it
    private BigDecimal openingMeter, closingMeter;
    private Long openingReadingId, closingReadingId;
    private BigDecimal hoursRun, hoursIncluded, extraHours;
    @Column(length = 600) private String lateReadingReason;                 // administrator used a reading taken after the month-end window
    private BigDecimal creditPreview;                                       // final bill: rent credit it will give for an early return (incl. GST)
    private Long invoiceId;                                                 // the tax invoice, once finalised with something to charge
    @Column(nullable = false) private BigDecimal subtotal = BigDecimal.ZERO;
    private String finalisedBy;
    private Instant finalisedAt;
    @Column(nullable = false) private Instant createdAt, updatedAt;

    public boolean isDraft() { return DRAFT.equals(status); }
}
