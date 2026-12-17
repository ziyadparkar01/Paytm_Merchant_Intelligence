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
 * Tracks a merchant intervention tied to a recommendation across approval, activation,
 * post-intervention ledger upload, and completion.
 */
@Entity
@Table(
    name = "recommendation_interventions",
    indexes = {
      @Index(name = "idx_intervention_merchant_owner", columnList = "merchant_id,owner_sub")
    }
)
public class RecommendationIntervention {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false, unique = true)
  private Long recommendationId;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(nullable = false, length = 300)
  private String description;

  @Column(name = "recommendation_category", length = 64)
  private String recommendationCategory;

  @Column(name = "intervention_status", nullable = false, length = 24)
  private String interventionStatus;

  @Column(name = "approved_at")
  private LocalDateTime approvedAt;

  @Column(name = "activated_at")
  private LocalDateTime activatedAt;

  @Column(name = "completed_at")
  private LocalDateTime completedAt;

  @Column(name = "measurement_start")
  private LocalDateTime measurementStart;

  @Column(name = "measurement_end")
  private LocalDateTime measurementEnd;

  @Column(name = "baseline_snapshot_id")
  private Long baselineSnapshotId;

  @Column(name = "post_batch_id", length = 64)
  private String postBatchId;

  @Column(columnDefinition = "TEXT")
  private String notes;

  public RecommendationIntervention() {
  }

  public RecommendationIntervention(
      Long recommendationId,
      String merchantId,
      String ownerSub,
      String description,
      String recommendationCategory,
      String interventionStatus,
      LocalDateTime approvedAt,
      Long baselineSnapshotId,
      String notes) {
    this.recommendationId = recommendationId;
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.description = description;
    this.recommendationCategory = recommendationCategory;
    this.interventionStatus = interventionStatus;
    this.approvedAt = approvedAt;
    this.baselineSnapshotId = baselineSnapshotId;
    this.notes = notes;
  }

  public void markActivated(LocalDateTime activatedAt, String note) {
    this.interventionStatus = CopilotRecommendation.STATUS_ACTIVATED;
    this.activatedAt = activatedAt;
    if (note != null && !note.isBlank()) {
      this.notes = note;
    }
  }

  public void attachPostBatch(
      String postBatchId,
      LocalDateTime measurementStart,
      LocalDateTime measurementEnd) {
    this.postBatchId = postBatchId;
    this.measurementStart = measurementStart;
    this.measurementEnd = measurementEnd;
  }

  public void markCompleted(LocalDateTime completedAt, String note) {
    this.interventionStatus = CopilotRecommendation.STATUS_COMPLETED;
    this.completedAt = completedAt;
    if (note != null && !note.isBlank()) {
      this.notes = note;
    }
  }

  public Long getId() { return id; }
  public Long getRecommendationId() { return recommendationId; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public String getDescription() { return description; }
  public String getRecommendationCategory() { return recommendationCategory; }
  public String getInterventionStatus() { return interventionStatus; }
  public LocalDateTime getApprovedAt() { return approvedAt; }
  public LocalDateTime getActivatedAt() { return activatedAt; }
  public LocalDateTime getCompletedAt() { return completedAt; }
  public LocalDateTime getMeasurementStart() { return measurementStart; }
  public LocalDateTime getMeasurementEnd() { return measurementEnd; }
  public Long getBaselineSnapshotId() { return baselineSnapshotId; }
  public String getPostBatchId() { return postBatchId; }
  public String getNotes() { return notes; }
}
