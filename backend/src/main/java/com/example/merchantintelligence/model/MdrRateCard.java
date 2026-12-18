package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Loadable MDR commercial rate card entry with explicit approval lifecycle, effective dates,
 * and strict provenance labeling (synthetic illustrative vs authorized pricing).
 */
@Entity
@Table(
    name = "mdr_rate_cards",
    uniqueConstraints = {
      @UniqueConstraint(name = "uk_rate_card_id_version", columnNames = {"rate_card_id", "version"})
    },
    indexes = {
      @Index(name = "idx_rate_card_owner_status", columnList = "owner_sub,approval_status"),
      @Index(name = "idx_rate_card_lookup", columnList = "merchant_category,payment_method,payment_flow")
    }
)
public class MdrRateCard {

  public static final String STATUS_DRAFT_IMPORTED = "DRAFT_IMPORTED";
  public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";
  public static final String STATUS_APPROVED = "APPROVED";
  public static final String STATUS_REJECTED = "REJECTED";
  public static final String STATUS_SUPERSEDED = "SUPERSEDED";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "rate_card_id", nullable = false, length = 64)
  private String rateCardId;

  @Column(nullable = false, length = 32)
  private String version;

  @Column(name = "merchant_category", nullable = false, length = 64)
  private String merchantCategory;

  @Column(name = "payment_method", nullable = false, length = 32)
  private String paymentMethod;

  @Column(name = "payment_flow", nullable = false, length = 32)
  private String paymentFlow;

  @Column(name = "mdr_bps", nullable = false, precision = 10, scale = 4)
  private BigDecimal mdrBps;

  @Column(name = "fixed_fee_inr", precision = 12, scale = 2)
  private BigDecimal fixedFeeInr;

  @Column(name = "gst_rate_pct", precision = 6, scale = 2)
  private BigDecimal gstRatePct;

  @Column(name = "effective_from", nullable = false)
  private LocalDate effectiveFrom;

  @Column(name = "effective_to")
  private LocalDate effectiveTo;

  @Column(name = "rate_source", nullable = false, length = 120)
  private String rateSource;

  @Column(name = "approval_status", nullable = false, length = 32)
  private String approvalStatus;

  @Column(name = "synthetic_illustrative", nullable = false)
  private boolean syntheticIllustrative;

  @Column(name = "created_at", nullable = false)
  private LocalDateTime createdAt;

  @Column(name = "reviewed_at")
  private LocalDateTime reviewedAt;

  @Column(name = "reviewed_by", length = 128)
  private String reviewedBy;

  public MdrRateCard() {
  }

  public MdrRateCard(
      String ownerSub,
      String rateCardId,
      String version,
      String merchantCategory,
      String paymentMethod,
      String paymentFlow,
      BigDecimal mdrBps,
      BigDecimal fixedFeeInr,
      BigDecimal gstRatePct,
      LocalDate effectiveFrom,
      LocalDate effectiveTo,
      String rateSource,
      String approvalStatus,
      boolean syntheticIllustrative,
      LocalDateTime createdAt) {
    this.ownerSub = ownerSub;
    this.rateCardId = rateCardId;
    this.version = version;
    this.merchantCategory = merchantCategory;
    this.paymentMethod = paymentMethod;
    this.paymentFlow = paymentFlow;
    this.mdrBps = mdrBps;
    this.fixedFeeInr = fixedFeeInr;
    this.gstRatePct = gstRatePct;
    this.effectiveFrom = effectiveFrom;
    this.effectiveTo = effectiveTo;
    this.rateSource = rateSource;
    this.approvalStatus = approvalStatus;
    this.syntheticIllustrative = syntheticIllustrative;
    this.createdAt = createdAt;
  }

  public Long getId() { return id; }
  public String getOwnerSub() { return ownerSub; }
  public String getRateCardId() { return rateCardId; }
  public String getVersion() { return version; }
  public String getMerchantCategory() { return merchantCategory; }
  public String getPaymentMethod() { return paymentMethod; }
  public String getPaymentFlow() { return paymentFlow; }
  public BigDecimal getMdrBps() { return mdrBps; }
  public BigDecimal getFixedFeeInr() { return fixedFeeInr; }
  public BigDecimal getGstRatePct() { return gstRatePct; }
  public LocalDate getEffectiveFrom() { return effectiveFrom; }
  public LocalDate getEffectiveTo() { return effectiveTo; }
  public String getRateSource() { return rateSource; }
  public String getApprovalStatus() { return approvalStatus; }
  public boolean isSyntheticIllustrative() { return syntheticIllustrative; }
  public LocalDateTime getCreatedAt() { return createdAt; }
  public LocalDateTime getReviewedAt() { return reviewedAt; }
  public String getReviewedBy() { return reviewedBy; }

  public void transitionStatus(String newStatus, String actor, LocalDateTime at) {
    this.approvalStatus = newStatus;
    this.reviewedBy = actor;
    this.reviewedAt = at;
  }
}
