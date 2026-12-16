package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Deposit money on a rental contract: received, kept against dues or damage (adjusted), or given back (refunded). */
@Entity @Getter @Setter
public class RentalDepositEntry {
    public static final String RECEIVED = "RECEIVED", ADJUSTED = "ADJUSTED", REFUNDED = "REFUNDED";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long contractId;
    @Column(nullable = false, length = 20) private String type;
    @Column(nullable = false) private BigDecimal amount;
    @Column(nullable = false) private LocalDate entryDate;
    @Column(length = 40) private String mode;           // Cash, Bank transfer, Cheque, UPI
    private String reference;
    @Column(length = 600) private String note;
    private Long userId;
    private String userName;
    private Instant at;
}
