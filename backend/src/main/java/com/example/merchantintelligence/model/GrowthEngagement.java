package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;

/**
 * Tracks internal Paytm Growth Desk review & engagement status for a merchant opportunity.
 * Never claims automatic merchant contact or automatic product activation.
 */
@Entity
@Table(
    name = "growth_engagements",
    uniqueConstraints = {
      @UniqueConstraint(name = "uk_growth_merchant_owner", columnNames = {"merchant_id", "owner_sub"})
    },
    indexes = {
      @Index(name = "idx_growth_status", columnList = "engagement_status")
    }
)
public class GrowthEngagement {

  public static final String STATUS_REVIEWED = "REVIEWED";
  public static final String STATUS_ENGAGEMENT_PLANNED = "ENGAGEMENT_PLANNED";
  public static final String STATUS_MERCHANT_INTERESTED = "MERCHANT_INTERESTED";
  public static final String STATUS_APPROVED = "APPROVED";
  public static final String STATUS_ACTIVATED = "ACTIVATED";
  public static final String STATUS_DECLINED = "DECLINED";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "opportunity_class", nullable = false, length = 64)
  private String opportunityClass;

  @Column(name = "product_fit", nullable = false, length = 64)
  private String productFit;

  @Column(name = "engagement_status", nullable = false, length = 32)
  private String engagementStatus;

  @Column(name = "action_plan", columnDefinition = "TEXT")
  private String actionPlan;

  @Column(columnDefinition = "TEXT")
  private String notes;

  @Column(name = "updated_by", nullable = false, length = 128)
  private String updatedBy;

  @Column(name = "updated_at", nullable = false)
  private LocalDateTime updatedAt;

  public GrowthEngagement() {
  }

  public GrowthEngagement(
      String merchantId,
      String ownerSub,
      String opportunityClass,
      String productFit,
      String engagementStatus,
      String actionPlan,
      String notes,
      String updatedBy,
      LocalDateTime updatedAt) {
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.opportunityClass = opportunityClass;
    this.productFit = productFit;
    this.engagementStatus = engagementStatus;
    this.actionPlan = actionPlan;
    this.notes = notes;
    this.updatedBy = updatedBy;
    this.updatedAt = updatedAt;
  }

  public Long getId() { return id; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public String getOpportunityClass() { return opportunityClass; }
  public String getProductFit() { return productFit; }
  public String getEngagementStatus() { return engagementStatus; }
  public String getActionPlan() { return actionPlan; }
  public String getNotes() { return notes; }
  public String getUpdatedBy() { return updatedBy; }
  public LocalDateTime getUpdatedAt() { return updatedAt; }

  public void update(
      String opportunityClass,
      String productFit,
      String engagementStatus,
      String actionPlan,
      String notes,
      String updatedBy,
      LocalDateTime updatedAt) {
    this.opportunityClass = opportunityClass;
    this.productFit = productFit;
    this.engagementStatus = engagementStatus;
    this.actionPlan = actionPlan;
    this.notes = notes;
    this.updatedBy = updatedBy;
    this.updatedAt = updatedAt;
  }
}
