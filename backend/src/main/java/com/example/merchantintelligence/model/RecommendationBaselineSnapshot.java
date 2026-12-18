package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Immutable baseline snapshot captured when a recommendation is approved.
 * Never overwritten once persisted; if baseline data was insufficient, available=false
 * and unavailableReason explains why.
 */
@Entity
@Table(
    name = "recommendation_baseline_snapshots",
    indexes = {
      @Index(name = "idx_baseline_merchant_owner", columnList = "merchant_id,owner_sub")
    }
)
public class RecommendationBaselineSnapshot {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "recommendation_id", nullable = false, unique = true)
  private Long recommendationId;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "source_batch_id", length = 64)
  private String sourceBatchId;

  @Column(name = "captured_at", nullable = false)
  private LocalDateTime capturedAt;

  @Column(name = "measurement_start")
  private LocalDateTime measurementStart;

  @Column(name = "measurement_end")
  private LocalDateTime measurementEnd;

  @Column(nullable = false)
  private boolean available;

  @Column(name = "unavailable_reason", length = 500)
  private String unavailableReason;

  @Column(name = "transaction_count", nullable = false)
  private long transactionCount;

  @Column(name = "total_volume_inr", precision = 12, scale = 2)
  private BigDecimal totalVolumeInr;

  @Column(name = "successful_volume_inr", precision = 12, scale = 2)
  private BigDecimal successfulVolumeInr;

  @Column(name = "failed_volume_inr", precision = 12, scale = 2)
  private BigDecimal failedVolumeInr;

  @Column(name = "success_rate_pct")
  private Double successRatePct;

  @Column(name = "failure_rate_pct")
  private Double failureRatePct;

  @Column(name = "upi_share_pct")
  private Double upiSharePct;

  @Column(name = "card_other_share_pct")
  private Double cardOtherSharePct;

  @Column(name = "avg_ticket_inr", precision = 12, scale = 2)
  private BigDecimal avgTicketInr;

  @Column(name = "high_ticket_count", nullable = false)
  private long highTicketCount;

  @Column(name = "high_ticket_failure_rate_pct")
  private Double highTicketFailureRatePct;

  @Column(name = "pending_settlement_inr", precision = 12, scale = 2)
  private BigDecimal pendingSettlementInr;

  @Column(name = "avg_settlement_delay_hours")
  private Double avgSettlementDelayHours;

  @Column(name = "settlement_metrics_available", nullable = false)
  private boolean settlementMetricsAvailable;

  @Column(name = "model_version", length = 32)
  private String modelVersion;

  @Column(name = "recommendation_category", length = 64)
  private String recommendationCategory;

  @Column(name = "reliability_status", length = 32)
  private String reliabilityStatus;

  @Column(name = "data_quality_status", length = 32)
  private String dataQualityStatus;

  @Column(name = "paytm_share_pct")
  private Double paytmSharePct;

  @Column(name = "other_provider_share_pct")
  private Double otherProviderSharePct;

  @Column(name = "unknown_provider_share_pct")
  private Double unknownProviderSharePct;

  @Column(name = "provider_attribution_coverage_pct")
  private Double providerAttributionCoveragePct;

  @Column(name = "paytm_attributed_count")
  private Long paytmAttributedCount;

  @Column(name = "paytm_attributed_value_inr", precision = 12, scale = 2)
  private BigDecimal paytmAttributedValueInr;

  public RecommendationBaselineSnapshot() {
  }

  public RecommendationBaselineSnapshot(
      Long recommendationId,
      String merchantId,
      String ownerSub,
      String sourceBatchId,
      LocalDateTime capturedAt,
      LocalDateTime measurementStart,
      LocalDateTime measurementEnd,
      boolean available,
      String unavailableReason,
      long transactionCount,
      BigDecimal totalVolumeInr,
      BigDecimal successfulVolumeInr,
      BigDecimal failedVolumeInr,
      Double successRatePct,
      Double failureRatePct,
      Double upiSharePct,
      Double cardOtherSharePct,
      BigDecimal avgTicketInr,
      long highTicketCount,
      Double highTicketFailureRatePct,
      BigDecimal pendingSettlementInr,
      Double avgSettlementDelayHours,
      boolean settlementMetricsAvailable,
      String modelVersion,
      String recommendationCategory,
      String reliabilityStatus,
      String dataQualityStatus) {
    this.recommendationId = recommendationId;
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.sourceBatchId = sourceBatchId;
    this.capturedAt = capturedAt;
    this.measurementStart = measurementStart;
    this.measurementEnd = measurementEnd;
    this.available = available;
    this.unavailableReason = unavailableReason;
    this.transactionCount = transactionCount;
    this.totalVolumeInr = totalVolumeInr;
    this.successfulVolumeInr = successfulVolumeInr;
    this.failedVolumeInr = failedVolumeInr;
    this.successRatePct = successRatePct;
    this.failureRatePct = failureRatePct;
    this.upiSharePct = upiSharePct;
    this.cardOtherSharePct = cardOtherSharePct;
    this.avgTicketInr = avgTicketInr;
    this.highTicketCount = highTicketCount;
    this.highTicketFailureRatePct = highTicketFailureRatePct;
    this.pendingSettlementInr = pendingSettlementInr;
    this.avgSettlementDelayHours = avgSettlementDelayHours;
    this.settlementMetricsAvailable = settlementMetricsAvailable;
    this.modelVersion = modelVersion;
    this.recommendationCategory = recommendationCategory;
    this.reliabilityStatus = reliabilityStatus;
    this.dataQualityStatus = dataQualityStatus;
  }

  public Long getId() { return id; }
  public Long getRecommendationId() { return recommendationId; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public String getSourceBatchId() { return sourceBatchId; }
  public LocalDateTime getCapturedAt() { return capturedAt; }
  public LocalDateTime getMeasurementStart() { return measurementStart; }
  public LocalDateTime getMeasurementEnd() { return measurementEnd; }
  public boolean isAvailable() { return available; }
  public String getUnavailableReason() { return unavailableReason; }
  public long getTransactionCount() { return transactionCount; }
  public BigDecimal getTotalVolumeInr() { return totalVolumeInr; }
  public BigDecimal getSuccessfulVolumeInr() { return successfulVolumeInr; }
  public BigDecimal getFailedVolumeInr() { return failedVolumeInr; }
  public Double getSuccessRatePct() { return successRatePct; }
  public Double getFailureRatePct() { return failureRatePct; }
  public Double getUpiSharePct() { return upiSharePct; }
  public Double getCardOtherSharePct() { return cardOtherSharePct; }
  public BigDecimal getAvgTicketInr() { return avgTicketInr; }
  public long getHighTicketCount() { return highTicketCount; }
  public Double getHighTicketFailureRatePct() { return highTicketFailureRatePct; }
  public BigDecimal getPendingSettlementInr() { return pendingSettlementInr; }
  public Double getAvgSettlementDelayHours() { return avgSettlementDelayHours; }
  public boolean isSettlementMetricsAvailable() { return settlementMetricsAvailable; }
  public String getModelVersion() { return modelVersion; }
  public String getRecommendationCategory() { return recommendationCategory; }
  public String getReliabilityStatus() { return reliabilityStatus; }
  public String getDataQualityStatus() { return dataQualityStatus; }
  public Double getPaytmSharePct() { return paytmSharePct; }
  public Double getOtherProviderSharePct() { return otherProviderSharePct; }
  public Double getUnknownProviderSharePct() { return unknownProviderSharePct; }
  public Double getProviderAttributionCoveragePct() { return providerAttributionCoveragePct; }
  public Long getPaytmAttributedCount() { return paytmAttributedCount; }
  public BigDecimal getPaytmAttributedValueInr() { return paytmAttributedValueInr; }

  public void applyProviderMix(
      Double paytmSharePct,
      Double otherProviderSharePct,
      Double unknownProviderSharePct,
      Double providerAttributionCoveragePct,
      Long paytmAttributedCount,
      BigDecimal paytmAttributedValueInr) {
    this.paytmSharePct = paytmSharePct;
    this.otherProviderSharePct = otherProviderSharePct;
    this.unknownProviderSharePct = unknownProviderSharePct;
    this.providerAttributionCoveragePct = providerAttributionCoveragePct;
    this.paytmAttributedCount = paytmAttributedCount;
    this.paytmAttributedValueInr = paytmAttributedValueInr;
  }
}
