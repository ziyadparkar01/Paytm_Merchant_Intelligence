package com.example.merchantintelligence.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Structured DTO payloads for Payment Mix Analytics, Deterministic Opportunity Scoring,
 * and BigDecimal-only MDR Commercial Scenario Simulation.
 */
public final class PaymentMixPayload {

  private PaymentMixPayload() {
  }

  public record PaymentMethodStat(
      String paymentMethod,
      long count,
      long successCount,
      long failedCount,
      BigDecimal valueInr,
      BigDecimal successfulValueInr,
      double valueSharePct,
      double countSharePct,
      double successRatePct,
      double failureRatePct
  ) {
  }

  public record ProviderStat(
      String provider,
      long count,
      long successCount,
      BigDecimal valueInr,
      BigDecimal eligibleValueInr,
      double valueShareOfAllPct,
      double eligibleValueShareOfAllPct,
      double countShareOfAllPct,
      Double successRatePct,
      String successRateNote
  ) {
  }

  public record PaymentFlowStat(
      String paymentFlow,
      long count,
      long successCount,
      long failedCount,
      BigDecimal valueInr,
      double valueSharePct,
      double countSharePct,
      Double successRatePct,
      Double failureRatePct,
      String flowOpportunityHint
  ) {
  }

  public record PaymentMixAlert(
      String alertKey,
      String severity,
      String title,
      String evidenceSummary,
      String comparisonPeriod,
      String calculationVersion
  ) {
  }

  public record FailureGroup(
      long count, BigDecimal amountInr, long bankTimeouts, long upiLimits,
      Map<String, Long> flowCounts) {}

  /** Recorded failed receipts above the threshold, never a revenue projection. */
  public record CaptureHold(
      BigDecimal thresholdInr, FailureGroup capture, FailureGroup hold, FailureGroup unclassified,
      long failedCount, BigDecimal failedAmountInr, boolean synthetic) {}

  /**
   * Observed direction of identifiable Paytm share between earlier and recent receipts in a single
   * uploaded statement. This is a ledger observation, not a forecast, and cannot prove cash switching
   * or attribute any change to an intervention.
   */
  public record ShareTrend(
      String status,
      Double earlierSharePct,
      Double recentSharePct,
      Double changePp,
      String comparisonPeriod,
      String evidenceSummary,
      String disclosure) {}

  public record PaymentMixReport(
      String merchantId,
      long totalVolumeCount,
      long successfulCount,
      BigDecimal totalValueInr,
      BigDecimal successfulValueInr,
      BigDecimal eligibleValueInr,
      BigDecimal avgTicketInr,
      BigDecimal classifiedEligibleValueInr,
      long classifiedCount,
      double providerValueCoveragePct,
      double providerCountCoveragePct,
      Double paytmPaymentSharePct,
      String paytmShareExplanation,
      Double paytmCountSharePct,
      Double otherProviderSharePct,
      double unknownProviderSharePct,
      List<PaymentMethodStat> paymentMethods,
      List<ProviderStat> providers,
      List<PaymentFlowStat> paymentFlows,
      List<String> flowOpportunityIndicators,
      List<PaymentMixAlert> alerts,
      List<String> dataQualityNotes,
      String calculationVersion,
      LocalDateTime analyzedAt,
      CaptureHold captureHold,
      ShareTrend shareTrend
  ) {
    public PaymentMixReport(
        String merchantId,
        long totalVolumeCount,
        long successfulCount,
        BigDecimal totalValueInr,
        BigDecimal successfulValueInr,
        BigDecimal eligibleValueInr,
        BigDecimal avgTicketInr,
        BigDecimal classifiedEligibleValueInr,
        long classifiedCount,
        double providerValueCoveragePct,
        double providerCountCoveragePct,
        Double paytmPaymentSharePct,
        String paytmShareExplanation,
        Double paytmCountSharePct,
        Double otherProviderSharePct,
        double unknownProviderSharePct,
        List<PaymentMethodStat> paymentMethods,
        List<ProviderStat> providers,
        List<PaymentMixAlert> alerts,
        List<String> dataQualityNotes,
        String calculationVersion,
        LocalDateTime analyzedAt) {
      this(merchantId, totalVolumeCount, successfulCount, totalValueInr, successfulValueInr,
          eligibleValueInr, avgTicketInr, classifiedEligibleValueInr, classifiedCount,
          providerValueCoveragePct, providerCountCoveragePct, paytmPaymentSharePct,
          paytmShareExplanation, paytmCountSharePct, otherProviderSharePct, unknownProviderSharePct,
          paymentMethods, providers, List.of(), List.of(), alerts, dataQualityNotes,
          calculationVersion, analyzedAt, null, null);
    }
  }

  public record MerchantOpportunityScore(
      String merchantId,
      String opportunityClass,
      String priorityLevel,
      int score,
      String scoringMethodology,
      boolean heuristicScore,
      Map<String, Object> supportingMetrics,
      String scoreReason,
      List<String> missingData,
      String suggestedNextAction,
      String reliability,
      String mlSegmentReference,
      String calculationVersion
  ) {
  }

  public record MdrSimulationRequest(
      BigDecimal existingMdrBps,
      BigDecimal proposedMdrBps,
      BigDecimal eligibleVolumeInr,
      String paymentMethod,
      BigDecimal expectedAdditionalPaytmVolumeInr,
      BigDecimal merchantIncentiveInr,
      BigDecimal processingCostBps,
      BigDecimal otherCostInr,
      BigDecimal gstRatePct
  ) {
  }

  public record MdrSimulationResponse(
      String paymentMethod,
      BigDecimal eligibleVolumeInr,
      BigDecimal existingMdrBps,
      BigDecimal proposedMdrBps,
      BigDecimal expectedAdditionalPaytmVolumeInr,
      BigDecimal merchantIncentiveInr,
      BigDecimal processingCostBps,
      BigDecimal otherCostInr,
      BigDecimal gstRatePct,
      BigDecimal merchantCurrentFeeInr,
      BigDecimal merchantProposedFeeInr,
      BigDecimal merchantEstimatedSavingsInr,
      BigDecimal merchantCurrentFeeWithGstInr,
      BigDecimal merchantProposedFeeWithGstInr,
      BigDecimal paytmGrossRevenueCurrentInr,
      BigDecimal paytmGrossRevenueProposedInr,
      BigDecimal paytmContributionCurrentInr,
      BigDecimal paytmContributionProposedInr,
      BigDecimal breakEvenIncrementalVolumeInr,
      String breakEvenStatus,
      List<String> missingInputs,
      List<String> assumptionsAndDisclaimers,
      String calculationVersion
  ) {
  }
}
