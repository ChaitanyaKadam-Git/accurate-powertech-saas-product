package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** A photo of the customer's site, taken on the site visit / survey and kept with the enquiry. */
@Entity @Getter @Setter @Table(indexes = @Index(columnList = "enquiryId"))
public class EnquiryPhoto {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore @Column(nullable = false) private Long enquiryId;
    @Column(nullable = false) private String imageKey;                    // StorageService key, shown through /api/files
    private Long userId;
    private String userName;
    private Instant at;
}
