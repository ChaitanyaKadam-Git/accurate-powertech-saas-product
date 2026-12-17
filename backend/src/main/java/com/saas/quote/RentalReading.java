package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

/** An hour-meter reading taken at the customer's site while the genset is on rent, always with a photo of the meter. */
@Entity @Getter @Setter
public class RentalReading {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long contractId;
    @Column(nullable = false) private LocalDateTime takenAt;
    @Column(nullable = false) private BigDecimal hourMeter;
    private Integer fuelPercent;
    @Column(nullable = false) private String imageKey;
    @Column(length = 600) private String note;
    private boolean meterChange;                        // the hour meter was replaced: hourMeter is the new meter's first value
    private BigDecimal oldMeterFinal;                   // last value of the meter that was removed
    @Column(length = 600) private String meterChangeReason;
    private Long userId;
    private String userName;
    @Column(nullable = false) private Instant createdAt;
}
