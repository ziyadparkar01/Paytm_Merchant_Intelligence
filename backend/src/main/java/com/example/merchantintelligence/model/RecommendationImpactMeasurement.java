package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * Append-only persisted before/after impact measurement record preserving calculation version,
 * comparability status, source batch IDs, and full deterministic JSON payload.
 */
@Entity
@Table(
    name = "recommendation_impact_measurements",
    indexes = {
      @Index(name = "idx_impact_reco_owner_time", columnList = "recommendation_id,owner_sub,measured_at"),
      @Index(name = "idx_impact_merchant_owner_time", columnList = "merchant_id,owner_sub,measured_at")
    }
)
public class RecommendationImpactMeasurement {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "baseline_snapshot_id")
  private Long baselineSnapshotId;

  @Column(name = "post_batch_id", length = 64)
  private String postBatchId;

  @Column(name = "calculation_version", nullable = false, length = 32)
  private String calculationVersion;

  @Column(name = "comparability_status", nullable = false, length = 32)
  private String comparabilityStatus;

  @Column(name = "measured_at", nullable = false)
  private LocalDateTime measuredAt;

  @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
  private String payloadJson;

  public RecommendationImpactMeasurement() {
  }

  public RecommendationImpactMeasurement(
      Long recommendationId,
      String merchantId,
      String ownerSub,
      Long baselineSnapshotId,
      String postBatchId,
      String calculationVersion,
      String comparabilityStatus,
      LocalDateTime measuredAt,
      String payloadJson) {
    this.recommendationId = recommendationId;
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.baselineSnapshotId = baselineSnapshotId;
    this.postBatchId = postBatchId;
    this.calculationVersion = calculationVersion;
    this.comparabilityStatus = comparabilityStatus;
    this.measuredAt = measuredAt;
    this.payloadJson = payloadJson;
  }

  public Long getId() { return id; }
  public Long getRecommendationId() { return recommendationId; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public Long getBaselineSnapshotId() { return baselineSnapshotId; }
  public String getPostBatchId() { return postBatchId; }
  public String getCalculationVersion() { return calculationVersion; }
  public String getComparabilityStatus() { return comparabilityStatus; }
  public LocalDateTime getMeasuredAt() { return measuredAt; }
  public String getPayloadJson() { return payloadJson; }
}
