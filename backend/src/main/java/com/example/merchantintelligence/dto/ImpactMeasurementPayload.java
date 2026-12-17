package com.example.merchantintelligence.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Shared Phase 3 DTO contracts for immutable baseline snapshots, intervention tracking,
 * post-intervention CSV uploads, comparability validation, before/after impact calculation,
 * forecast-vs-actual evaluation, and honest non-causal interpretation.
 */
public final class ImpactMeasurementPayload {

  private ImpactMeasurementPayload() {
  }

  public record BaselineSnapshotResponse(
      Long id,
      Long recommendationId,
      String merchantId,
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
      String dataQualityStatus
  ) {
  }

  public record InterventionResponse(
      Long id,
      Long recommendationId,
      String merchantId,
      String description,
      String recommendationCategory,
      String interventionStatus,
      LocalDateTime approvedAt,
      LocalDateTime activatedAt,
      LocalDateTime completedAt,
      LocalDateTime measurementStart,
      LocalDateTime measurementEnd,
      Long baselineSnapshotId,
      String postBatchId,
      String notes
  ) {
  }

  public record PostInterventionUploadResponse(
      Long recommendationId,
      String merchantId,
      String batchId,
      String originalFilename,
      LocalDateTime uploadedAt,
      LocalDateTime measurementStart,
      LocalDateTime measurementEnd,
      int validRowCount,
      int insertedCount,
      int duplicateSkippedCount,
      int rejectedCount,
      List<String> rowErrors,
      String currency,
      String message
  ) {
  }

  public record ComparabilityReport(
      String status,
      long baselineDurationDays,
      long postDurationDays,
      boolean normalizedToDaily,
      List<String> checksPassed,
      List<String> warnings,
      List<String> blockingReasons
  ) {
  }

  public record ImpactMetricDelta(
      String metricKey,
      String label,
      String unit,
      BigDecimal baselineValue,
      BigDecimal postValue,
      BigDecimal absoluteDiff,
      Double pctDiff,
      Double percentagePointDiff,
      String direction,
      boolean available,
      String explanation
  ) {
  }

  public record ForecastVsActualReport(
      boolean comparable,
      BigDecimal originalForecastInr,
      BigDecimal forecastLowerInr,
      BigDecimal forecastUpperInr,
      LocalDateTime predictionTimestamp,
      int forecastHorizonDays,
      String modelVersion,
      BigDecimal observedPostResultInr,
      BigDecimal forecastErrorInr,
      Double forecastErrorPct,
      BigDecimal baselineToPostChangeInr,
      String uncertaintyNote,
      String explanation
  ) {
  }

  public record ImpactInterpretation(
      String overallHeadline,
      List<String> improvements,
      List<String> deteriorations,
      List<String> unchangedMetrics,
      List<String> missingMetrics,
      String comparisonReliability,
      List<String> limitations
  ) {
  }

  public record ImpactMeasurementResponse(
      Long id,
      Long recommendationId,
      String merchantId,
      String calculationVersion,
      LocalDateTime measuredAt,
      BaselineSnapshotResponse baseline,
      InterventionResponse intervention,
      ComparabilityReport comparability,
      List<ImpactMetricDelta> metrics,
      ForecastVsActualReport forecastVsActual,
      ImpactInterpretation interpretation
  ) {
  }
}
