package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One genset given on rent to one customer: the terms agreed, the genset that serves it, and where it stands. Its deposit
 * entries, dispatch record and return record hang on it.
 */
@Entity @Getter @Setter
public class RentalContract {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long tenantId;
    @Column(nullable = false, length = 60) private String refNo;            // RNT/<year>/<n>
    @Column(nullable = false) private Long customerId;
    private Long enquiryId, quotationId;
    private Long gensetId;                                                  // optional while DRAFT
    @Column(length = 600) private String siteAddress;
    private String siteContact;
    @Column(length = 40) private String sitePhone;
    private LocalDate startDate, expectedEndDate;
    @Column(nullable = false, length = 10) private String rentBasis = "MONTH";   // MONTH | DAY
    @Column(nullable = false) private BigDecimal rentAmount;
    private BigDecimal hoursIncluded, extraHourRate;
    @Column(nullable = false, length = 10) private String fuelBy = "CUSTOMER";   // CUSTOMER | OWNER
    @Column(nullable = false) private BigDecimal depositRequired = BigDecimal.ZERO;
    private BigDecimal transportCharge, operatorCharge;
    private LocalDate signedOn;                                             // the day the customer signed the agreement
    @Column(nullable = false, length = 20) private String status = RentalStatus.DRAFT.name();
    private LocalDate billedUpTo;                                           // rent and usage up to this day were billed outside the software
    private BigDecimal billedUpToMeter;                                     // hour meter on that day
    private boolean openingEntry;                                           // entered as "already on rent" at go-live
    @Column(length = 600) private String overrideReason;                    // dispatch allowed without signature / deposit
    private String overrideBy;
    private Long ownerId;
    @Column(length = 2000) private String notes;
    @JsonIgnore private Long createdBy;
    private Instant createdAt, updatedAt;

    public RentalStatus statusValue() { return RentalStatus.valueOf(status); }
}
