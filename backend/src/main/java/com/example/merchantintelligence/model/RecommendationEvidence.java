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
 * Immutable, append-only evidence snapshot for a recommendation decision. Tenant isolation is
 * enforced through the ownerSub / merchantId string columns; there are no JPA relationships.
 */
@Entity
@Table(
    name = "recommendation_evidence",
    indexes = {
      @Index(
          name = "idx_recommendation_evidence_reco_owner",
          columnList = "recommendation_id,owner_sub"
      )
    }
)
public class RecommendationEvidence {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "merchant_id", length = 64)
  private String merchantId;

  @Column(name = "model_version", length = 32)
  private String modelVersion;

  @Column(name = "reliability_status", length = 32)
  private String reliabilityStatus;

  @Column(name = "data_quality_status", length = 32)
  private String dataQualityStatus;

  @Column(name = "trace_json", columnDefinition = "TEXT")
  private String traceJson;

  @Column(name = "snapshot_json", columnDefinition = "TEXT")
  private String snapshotJson;

  @Column(name = "captured_at")
  private LocalDateTime capturedAt;

  protected RecommendationEvidence() {
  }

  public RecommendationEvidence(
      Long recommendationId,
      String ownerSub,
      String merchantId,
      String modelVersion,
      String reliabilityStatus,
      String dataQualityStatus,
      String traceJson,
      String snapshotJson,
      LocalDateTime capturedAt) {
    this.recommendationId = recommendationId;
    this.ownerSub = ownerSub;
    this.merchantId = merchantId;
    this.modelVersion = modelVersion;
    this.reliabilityStatus = reliabilityStatus;
    this.dataQualityStatus = dataQualityStatus;
    this.traceJson = traceJson;
    this.snapshotJson = snapshotJson;
    this.capturedAt = capturedAt;
  }

  public RecommendationEvidence(
      Long id,
      Long recommendationId,
      String ownerSub,
      String merchantId,
      String modelVersion,
      String reliabilityStatus,
      String dataQualityStatus,
      String traceJson,
      String snapshotJson,
      LocalDateTime capturedAt) {
    this(recommendationId, ownerSub, merchantId, modelVersion, reliabilityStatus,
        dataQualityStatus, traceJson, snapshotJson, capturedAt);
    this.id = id;
  }

  public Long getId() { return id; }
  public Long getRecommendationId() { return recommendationId; }
  public String getOwnerSub() { return ownerSub; }
  public String getMerchantId() { return merchantId; }
  public String getModelVersion() { return modelVersion; }
  public String getReliabilityStatus() { return reliabilityStatus; }
  public String getDataQualityStatus() { return dataQualityStatus; }
  public String getTraceJson() { return traceJson; }
  public String getSnapshotJson() { return snapshotJson; }
  public LocalDateTime getCapturedAt() { return capturedAt; }
}
