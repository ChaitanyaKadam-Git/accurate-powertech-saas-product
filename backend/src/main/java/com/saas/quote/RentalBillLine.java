package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;

/** One charge on a rent bill. OTHER lines are typed by a person and never recalculated; the rest come from the calculator. */
@Entity @Getter @Setter
public class RentalBillLine {
    public static final String RENT = "RENT", OPERATOR = "OPERATOR", TRANSPORT = "TRANSPORT", EXTRA_HOURS = "EXTRA_HOURS", DIESEL = "DIESEL", OTHER = "OTHER";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long billId;
    @Column(nullable = false) private int position;
    @Column(nullable = false, length = 20) private String kind;
    @Column(nullable = false) private String description;
    @Column(nullable = false) private BigDecimal qty = BigDecimal.ONE;
    @Column(length = 20) private String uom;
    private BigDecimal rate;
    @Column(nullable = false) private BigDecimal amount = BigDecimal.ZERO;
    private Long fuelEntryId;
}
