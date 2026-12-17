package com.saas.quote;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** The number of a tax invoice that was issued and then withdrawn. Kept so that the number is never given to another invoice. */
@Entity @Getter @Setter
public class VoidDocNumber {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(nullable = false) private Long tenantId;
    @Column(nullable = false) private String refNo;
    @Column(length = 600) private String reason;
    private String voidedBy;
    @Column(nullable = false) private Instant voidedAt;
}
