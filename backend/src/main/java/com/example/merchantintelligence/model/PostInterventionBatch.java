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
 * Tracks a post-intervention CSV upload batch linked to a recommendation, enforcing
 * duplicate batch detection via SHA-256 content hash and recording the measurement window.
 */
@Entity
@Table(
    name = "post_intervention_batches",
    uniqueConstraints = {
      @UniqueConstraint(name = "uk_post_batch_reco_hash", columnNames = {"recommendation_id", "content_sha256"})
    },
    indexes = {
      @Index(name = "idx_post_batch_reco_owner", columnList = "recommendation_id,owner_sub")
    }
)
public class PostInterventionBatch {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "batch_id", nullable = false, unique = true, length = 64)
  private String batchId;

  @Column(name = "recommendation_id", nullable = false)
  private Long recommendationId;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "content_sha256", nullable = false, length = 64)
  private String contentSha256;

  @Column(name = "original_filename", length = 255)
  private String originalFilename;

  @Column(name = "uploaded_at", nullable = false)
  private LocalDateTime uploadedAt;

  @Column(name = "measurement_start")
  private LocalDateTime measurementStart;

  @Column(name = "measurement_end")
  private LocalDateTime measurementEnd;

  @Column(name = "valid_row_count", nullable = false)
  private int validRowCount;

  @Column(name = "inserted_count", nullable = false)
  private int insertedCount;

  @Column(name = "duplicate_skipped_count", nullable = false)
  private int duplicateSkippedCount;

  @Column(name = "rejected_count", nullable = false)
  private int rejectedCount;

  @Column(nullable = false, length = 16)
  private String currency;

  @Column(name = "schema_signature", length = 120)
  private String schemaSignature;

  public PostInterventionBatch() {
  }

  public PostInterventionBatch(
      String batchId,
      Long recommendationId,
      String merchantId,
      String ownerSub,
      String contentSha256,
      String originalFilename,
      LocalDateTime uploadedAt,
      LocalDateTime measurementStart,
      LocalDateTime measurementEnd,
      int validRowCount,
      int insertedCount,
      int duplicateSkippedCount,
      int rejectedCount,
      String currency,
      String schemaSignature) {
    this.batchId = batchId;
    this.recommendationId = recommendationId;
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.contentSha256 = contentSha256;
    this.originalFilename = originalFilename;
    this.uploadedAt = uploadedAt;
    this.measurementStart = measurementStart;
    this.measurementEnd = measurementEnd;
    this.validRowCount = validRowCount;
    this.insertedCount = insertedCount;
    this.duplicateSkippedCount = duplicateSkippedCount;
    this.rejectedCount = rejectedCount;
    this.currency = currency;
    this.schemaSignature = schemaSignature;
  }

  public Long getId() { return id; }
  public String getBatchId() { return batchId; }
  public Long getRecommendationId() { return recommendationId; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public String getContentSha256() { return contentSha256; }
  public String getOriginalFilename() { return originalFilename; }
  public LocalDateTime getUploadedAt() { return uploadedAt; }
  public LocalDateTime getMeasurementStart() { return measurementStart; }
  public LocalDateTime getMeasurementEnd() { return measurementEnd; }
  public int getValidRowCount() { return validRowCount; }
  public int getInsertedCount() { return insertedCount; }
  public int getDuplicateSkippedCount() { return duplicateSkippedCount; }
  public int getRejectedCount() { return rejectedCount; }
  public String getCurrency() { return currency; }
  public String getSchemaSignature() { return schemaSignature; }
}
