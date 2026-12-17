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
 * Immutable, append-only audit record of a recommendation lifecycle status transition.
 * Tenant isolation is enforced through the ownerSub string column; no JPA relationships.
 */
@Entity
@Table(
    name = "recommendation_lifecycle_audit",
    indexes = {
      @Index(
          name = "idx_lifecycle_audit_reco_owner_time",
          columnList = "recommendation_id,owner_sub,occurred_at"
      )
    }
)
public class LifecycleAudit {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "from_status", length = 32)
  private String fromStatus;

  @Column(name = "to_status", nullable = false, length = 32)
  private String toStatus;

  @Column(name = "occurred_at", nullable = false)
  private LocalDateTime occurredAt;

  @Column(name = "actor", length = 128)
  private String actor;

  @Column(name = "note", columnDefinition = "TEXT")
  private String note;

  @Column(name = "model_version", length = 32)
  private String modelVersion;

  protected LifecycleAudit() {
  }

  public LifecycleAudit(
      Long recommendationId,
      String ownerSub,
      String fromStatus,
      String toStatus,
      LocalDateTime occurredAt,
      String actor,
      String note,
      String modelVersion) {
    this.recommendationId = recommendationId;
    this.ownerSub = ownerSub;
    this.fromStatus = fromStatus;
    this.toStatus = toStatus;
    this.occurredAt = occurredAt;
    this.actor = actor;
    this.note = note;
    this.modelVersion = modelVersion;
  }

  public LifecycleAudit(
      Long id,
      Long recommendationId,
      String ownerSub,
      String fromStatus,
      String toStatus,
      LocalDateTime occurredAt,
      String actor,
      String note,
      String modelVersion) {
    this(recommendationId, ownerSub, fromStatus, toStatus, occurredAt, actor, note, modelVersion);
    this.id = id;
  }

  public Long getId() { return id; }
  public Long getRecommendationId() { return recommendationId; }
  public String getOwnerSub() { return ownerSub; }
  public String getFromStatus() { return fromStatus; }
  public String getToStatus() { return toStatus; }
  public LocalDateTime getOccurredAt() { return occurredAt; }
  public String getActor() { return actor; }
  public String getNote() { return note; }
  public String getModelVersion() { return modelVersion; }
}
