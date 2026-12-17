package com.example.merchantintelligence.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Structured Phase 2 explainability, data quality, self-historical comparison,
 * multi-option recommendation comparison, and lifecycle audit payloads.
 */
public final class MerchantIntelligencePayload {

  private MerchantIntelligencePayload() {
  }

  public record DataQualityIssue(
      String code,
      String severity,
      String label,
      long affectedCount,
      String impact
  ) {
  }

  public record DataQualityReport(
      String dataQualityStatus,
      String modelReliability,
      boolean cashEvidencePresent,
      List<DataQualityIssue> issues,
      List<String> impactSummary
  ) {
  }

  public record HistoricalSelfComparison(
      boolean baselineAvailable,
      String periodLabel,
      int priorTxCount,
      int recentTxCount,
      double volumeChangePct,
      double priorSuccessRatePct,
      double recentSuccessRatePct,
      double successRateDeltaPp,
      double priorAvgTicketInr,
      double recentAvgTicketInr,
      double highTicketFailRatePct,
      double lowTicketFailRatePct,
      String comparisonBasisNote
  ) {
  }

  public record StructuredEvidence(
      List<String> observedFacts,
      List<String> detectedPatterns,
      List<String> possibleExplanations,
      List<String> recommendedActions,
      List<String> expectedOutcomes,
      List<String> limitationsAndUncertainty
  ) {
  }

  public record RecommendationAlternative(
      String recommendationCategory,
      String actionCode,
      String title,
      boolean eligible,
      String eligibilityRequirements,
      String supportingEvidence,
      String expectedBenefit,
      String possibleTradeOffs,
      String operationalComplexity,
      String risks,
      String dataConfidence,
      int priorityScore,
      boolean recommended
  ) {
  }

  public record RecommendationComparison(
      String preferredCategory,
      String preferredRationale,
      List<RecommendationAlternative> alternatives
  ) {
  }

  public record LifecycleTransition(
      String fromStatus,
      String toStatus,
      LocalDateTime timestamp,
      String actor,
      String note
  ) {
  }
}
