package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * The genset going out (DISPATCH) or coming back (RETURN) on a rental contract: meter, fuel, condition checklist and who
 * received it. Saved as a draft first; only completing it moves the contract and the genset.
 */
@Entity @Getter @Setter
public class RentalHandover {
    public static final String DISPATCH = "DISPATCH", RETURN = "RETURN";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long contractId;
    @Column(nullable = false, length = 10) private String kind;
    private LocalDateTime at;
    private BigDecimal hourMeter;
    private Integer fuelPercent;
    @JsonIgnore @Column(name = "checklist", columnDefinition = "text") private String checklistJson;   // [{item, ok, remark}]
    private String receivedBy;
    @Column(length = 40) private String receivedPhone;
    @Column(length = 60) private String vehicleNo, challanNo;
    @Column(length = 2000) private String notes;
    private boolean completed;
    private Instant completedAt;
    private boolean openingEntry;
    private Long userId;
    private String userName;
    private Instant createdAt, updatedAt;
}
