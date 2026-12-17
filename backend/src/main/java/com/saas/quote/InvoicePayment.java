package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * Anything that settles a tax invoice, or gives money back on it: money received (with the TDS the customer kept back),
 * deposit kept against it, a rent credit for an early return, and a refund of such a credit.
 */
@Entity @Getter @Setter
public class InvoicePayment {
    public static final String MANUAL = "MANUAL", DEPOSIT = "DEPOSIT", RENT_CREDIT = "RENT_CREDIT", REFUND = "REFUND";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long tenantId;
    @Column(nullable = false) private Long quotationId;         // the tax invoice
    private Long customerId;
    @Column(nullable = false) private LocalDate payDate;
    @Column(nullable = false) private BigDecimal amount;
    @Column(nullable = false) private BigDecimal tdsAmount = BigDecimal.ZERO;
    @Column(length = 40) private String mode;                   // Cash, Bank transfer, Cheque, UPI
    private String reference;
    @Column(length = 600) private String note;
    @Column(nullable = false, length = 15) private String source = MANUAL;
    private Long depositEntryId;                                // DEPOSIT: the "adjusted" entry of the contract's deposit
    private Long billId;                                        // RENT_CREDIT: the final bill that gave it
    private Long userId;
    private String userName;
    @Column(nullable = false) private Instant createdAt;

    /** What the entry takes off the invoice's balance. A refund puts it back. */
    public BigDecimal settles() { return REFUND.equals(source) ? amount.negate() : amount.add(tdsAmount == null ? BigDecimal.ZERO : tdsAmount); }
}
