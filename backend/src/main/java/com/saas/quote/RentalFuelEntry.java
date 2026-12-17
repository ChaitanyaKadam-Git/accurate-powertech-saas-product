package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;

/** Diesel the owner filled into a genset on rent, charged to the customer on the next bill. */
@Entity @Getter @Setter
public class RentalFuelEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long contractId;
    @Column(nullable = false) private LocalDate entryDate;
    @Column(nullable = false) private BigDecimal litres, rate;
    @Column(length = 600) private String note;
    private String imageKey;
    private Long billId;                    // the bill that charged it, once that bill is final
    private Long userId;
    private String userName;
    @Column(nullable = false) private Instant createdAt;

    public BigDecimal getAmount() { return litres.multiply(rate).setScale(2, RoundingMode.HALF_UP); }
    public boolean isLocked() { return billId != null; }
}
