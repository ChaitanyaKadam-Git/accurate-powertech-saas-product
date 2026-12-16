package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** A photo taken at dispatch or return: the genset's condition, the meter, the fuel gauge, the signed sheet. */
@Entity @Getter @Setter
public class RentalHandoverPhoto {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long handoverId;
    @Column(nullable = false) private String imageKey;
    private String caption;
    private Long userId;
    private String userName;
    private Instant at;
}
