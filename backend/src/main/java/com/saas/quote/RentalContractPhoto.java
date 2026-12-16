package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** One page of the signed rental agreement, kept as a picture. */
@Entity @Getter @Setter
public class RentalContractPhoto {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long contractId;
    @Column(nullable = false) private String imageKey;
    private Long userId;
    private String userName;
    private Instant at;
}
