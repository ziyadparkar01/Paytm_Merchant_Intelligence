package com.example.merchantintelligence.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Comprehensive smart analytics, failure diagnostics, anomaly alerts, and payment-mix insights.
 */
public record SmartAnalyticsResponse(
    PeriodComparison weeklyComparison,
    PeriodComparison monthlyComparison,
    List<ChannelReliability> channelReliability,
    List<FailureReasonStat> topFailureReasons,
    PeakActivity peakActivity,
    PaymentMixEconomics paymentMixEconomics,
    List<AnomalyAlert> anomalies,
    List<GrowthRecommendation> recommendations,
    String businessSummary
) {

  public record PeriodComparison(
      String label,
      BigDecimal currentVolume,
      BigDecimal previousVolume,
      double volumeChangePct,
      double currentSuccessRate,
      double previousSuccessRate,
      double successRateDelta
  ) {
  }

  public record ChannelReliability(
      String paymentChannel,
      String paymentMethod,
      long totalCount,
      long failedCount,
      double failureRatePct,
      BigDecimal successfulVolume,
      BigDecimal feePaid,
      String topFailureReason
  ) {
  }

  public record FailureReasonStat(
      String reason,
      long count,
      BigDecimal lostVolume
  ) {
  }

  public record PeakActivity(
      String peakHourWindow,
      long peakHourTransactions,
      String peakDayOfWeek,
      long peakDayTransactions,
      String highestDayDate,
      BigDecimal highestDayVolume
  ) {
  }

  public record PaymentMixEconomics(
      double upiVolumeSharePct,
      Double paytmChannelSharePct,
      BigDecimal totalFeesPaid,
      BigDecimal estimatedMonthlyFeeSavingsIfShift
  ) {
  }

  public record AnomalyAlert(
      String type,
      String severity,
      String title,
      String description
  ) {
  }

  public record GrowthRecommendation(
      String priority,
      String title,
      String impact,
      String rationale
  ) {
  }
}
