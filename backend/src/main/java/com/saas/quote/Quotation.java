package com.saas.quote;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Entity @Getter @Setter
public class Quotation {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @JsonIgnore private Long ownerId;       // the company (tenant) that owns the record
    @JsonIgnore private Long createdBy;     // the person who created it (null on records made before roles existed)

    @Column(nullable = false, length = 20) private String businessLine = BusinessLine.SOLAR.name();   // SOLAR | GENSET
    @Column(nullable = false, length = 20) private String docType = DocType.QUOTATION.name();   // QUOTATION | PROFORMA | INVOICE
    private Long templateId;                // the template it started from (informational)
    private String pdfTitle;                // overrides the built-in PDF title when set
    private boolean showCover = true;
    private boolean showLetter = true;
    @Column(columnDefinition = "TEXT") private String letterText;      // wording of the cover letter; empty = the built-in letter (DefaultLetter)
    private Long rentalBillId;              // tax invoice made from a rent bill: changed only through that bill
    private Long sourceId;                  // proforma / invoice: the document it was created from
    private String poNo;                    // customer's purchase order reference, printed on invoices
    private java.time.LocalDate dueDate;    // invoices: payment due date
    private Long customerId;                // the customer master record, when known
    private Long enquiryId;                 // the enquiry (customer flow) this statement was made for, if any
    private String refNo;
    private LocalDate quoteDate = LocalDate.now();
    private String clientName;
    @Column(length = 600) private String clientAddress;
    private String contactPerson;
    private String phone;
    private String projectLocation;
    private BigDecimal capacityKw = new BigDecimal("30");
    private BigDecimal gstPercent = new BigDecimal("8.9");
    private boolean showItemPrices = true;

    // rental offer (genset quotations only): rent, hours and deposit are per genset; items then hold the one-time charges
    private boolean rental;
    @Column(length = 10) private String rentBasis;      // MONTH | DAY
    private BigDecimal rentAmount;
    private Integer rentalPeriod;                        // counted in the rent basis (months or days)
    private BigDecimal hoursIncluded;                    // running hours covered by the rent, per month or per day
    private BigDecimal extraHourRate;
    @Column(length = 10) private String fuelBy;         // CUSTOMER (dry hire) | OWNER (wet hire)
    private BigDecimal depositAmount;
    private Integer rentalQuantity;                      // gensets of this size; one rental contract per genset

    @Column(columnDefinition = "TEXT") private String paymentTerms;   // when empty, the standard payment terms are used
    private String coverImageKey;                                      // overrides the company's default cover image
    private String signatoryName, signatoryTitle, signatoryPhone, signatoryEmail;   // override the company defaults

    @Column(columnDefinition = "TEXT") private String scopeText;    // variable scope of work, one bullet per line
    @Column(columnDefinition = "TEXT") private String inclusions;
    @Column(columnDefinition = "TEXT") private String exclusions;

    // approval, set by the server only: a value sent with the form is ignored
    @JsonProperty(access = JsonProperty.Access.READ_ONLY) @Enumerated(EnumType.STRING) @Column(length = 20) private ApprovalStatus approvalStatus;   // empty on proforma and tax invoices
    @JsonProperty(access = JsonProperty.Access.READ_ONLY) private Instant submittedAt, decidedAt, sentAt;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY) private String submittedByName, decidedByName;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY) @Column(length = 1000) private String decisionNote;     // why it was sent back

    @OneToMany(mappedBy = "quotation", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sno ASC")
    private List<QuoteItem> items = new ArrayList<>();

    @OneToMany(mappedBy = "quotation", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position ASC")
    private List<QuoteSection> sections = new ArrayList<>();

    // computed, serialized to JSON
    // tax invoices only, filled in when the document is read: what has been settled against it
    @Transient @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY) private BigDecimal settled, balance;
    @Transient @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY) private String payStatus;

    public BigDecimal getSubtotal() {
        return items.stream().map(QuoteItem::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    public BigDecimal getGstAmount() {
        BigDecimal p = gstPercent == null ? BigDecimal.ZERO : gstPercent;
        return getSubtotal().multiply(p).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }
    public BigDecimal getTotal() { return getSubtotal().add(getGstAmount()); }

    /** A quotation nobody has approved yet: it must not reach the customer. Invoices never need approval. */
    public boolean unapproved() { return DocType.of(docType) == DocType.QUOTATION && approvalStatus != ApprovalStatus.APPROVED; }
}
