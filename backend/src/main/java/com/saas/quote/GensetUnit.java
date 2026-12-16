package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;

/** Masters > Genset fleet: one physical genset that is given on rent (not a catalogue model, which is a Product). */
@Entity @Getter @Setter
public class GensetUnit {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long tenantId;
    @Column(nullable = false, length = 60) private String code;            // asset number, unique in the company
    @Column(length = 120) private String serialNo;
    private String make, model;
    @Column(nullable = false) private BigDecimal kva;
    @Column(nullable = false, length = 10) private String phase = "THREE";  // SINGLE | THREE
    private BigDecimal tankLitres;
    private Integer yearOfManufacture;
    private BigDecimal hourMeter;                                           // latest known reading; written by dispatch and return
    @Column(nullable = false, length = 20) private String status = GensetStatus.AVAILABLE.name();
    private String location;                                                // yard, or the site while on rent
    private Long productId;
    @Column(length = 2000) private String notes;
    private boolean active = true;
    @JsonIgnore private Long createdBy;
    private Instant createdAt, updatedAt;

    public GensetStatus statusValue() { return GensetStatus.valueOf(status); }
    public String getStatusLabel() { return statusValue().label; }
}
