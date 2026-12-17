package com.example.merchantintelligence.ml;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 16 strictly PII-free numerical features extracted from a merchant's normalized
 * transaction history, plus operational counters and data-quality diagnostics
 * used by the prediction reliability layer.
 */
public record MerchantFeatures(
    double totalVolumeInr,
    double monthlyDigitalVolumeInr,
    double upiVolumeInr,
    double upiCountShare,
    double upiValueShare,
    double cardOtherShare,
    double avgTicketInr,
    double medianTicketInr,
    double highTicketOver2kCount,
    double highTicketOver2kShare,
    double failedShare,
    double cancelledAbandonedShare,
    double recentGrowthRate,
    double avgSettlementDelayHours,
    double pendingSettlementInr,
    double repeatCustomerFrequency,
    int transactionCount,
    int observedDays,
    int highTicketFailedCount,
    double highTicketFailureRate,
    double p90TicketInr,
    double pendingSettlementCount,
    double nonUpiVolumeInr,
    int missingTimestampCount,
    int missingSettledAtCount,
    int invalidAmountCount,
    boolean settlementDataObserved,
    int duplicateTransactionCount,
    int recentWindowTxCount,
    int priorWindowTxCount,
    double recentSuccessRate,
    double priorSuccessRate,
    double recentAvgTicketInr,
    double priorAvgTicketInr,
    double lowTicketFailureRate
) {

  public static final List<String> FEATURE_NAMES = List.of(
      "total_volume_inr",
      "monthly_digital_volume_inr",
      "upi_volume_inr",
      "upi_count_share",
      "upi_value_share",
      "card_other_share",
      "avg_ticket_inr",
      "median_ticket_inr",
      "high_ticket_over_2k_count",
      "high_ticket_over_2k_share",
      "failed_share",
      "cancelled_abandoned_share",
      "recent_growth_rate",
      "avg_settlement_delay_hours",
      "pending_settlement_inr",
      "repeat_customer_frequency"
  );

  public MerchantFeatures(
      double totalVolumeInr,
      double monthlyDigitalVolumeInr,
      double upiVolumeInr,
      double upiCountShare,
      double upiValueShare,
      double cardOtherShare,
      double avgTicketInr,
      double medianTicketInr,
      double highTicketOver2kCount,
      double highTicketOver2kShare,
      double failedShare,
      double cancelledAbandonedShare,
      double recentGrowthRate,
      double avgSettlementDelayHours,
      double pendingSettlementInr,
      double repeatCustomerFrequency,
      int transactionCount,
      int observedDays,
      int highTicketFailedCount,
      double highTicketFailureRate,
      double p90TicketInr,
      double pendingSettlementCount,
      double nonUpiVolumeInr,
      int missingTimestampCount,
      int missingSettledAtCount,
      int invalidAmountCount,
      boolean settlementDataObserved) {
    this(totalVolumeInr, monthlyDigitalVolumeInr, upiVolumeInr, upiCountShare,
        upiValueShare, cardOtherShare, avgTicketInr, medianTicketInr,
        highTicketOver2kCount, highTicketOver2kShare, failedShare,
        cancelledAbandonedShare, recentGrowthRate, avgSettlementDelayHours,
        pendingSettlementInr, repeatCustomerFrequency, transactionCount,
        observedDays, highTicketFailedCount, highTicketFailureRate,
        p90TicketInr, pendingSettlementCount, nonUpiVolumeInr,
        missingTimestampCount, missingSettledAtCount, invalidAmountCount, settlementDataObserved,
        0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0);
  }

  public MerchantFeatures(
      double totalVolumeInr,
      double monthlyDigitalVolumeInr,
      double upiVolumeInr,
      double upiCountShare,
      double upiValueShare,
      double cardOtherShare,
      double avgTicketInr,
      double medianTicketInr,
      double highTicketOver2kCount,
      double highTicketOver2kShare,
      double failedShare,
      double cancelledAbandonedShare,
      double recentGrowthRate,
      double avgSettlementDelayHours,
      double pendingSettlementInr,
      double repeatCustomerFrequency,
      int transactionCount,
      int observedDays,
      int highTicketFailedCount,
      double highTicketFailureRate,
      double p90TicketInr,
      double pendingSettlementCount,
      double nonUpiVolumeInr) {
    this(totalVolumeInr, monthlyDigitalVolumeInr, upiVolumeInr, upiCountShare,
        upiValueShare, cardOtherShare, avgTicketInr, medianTicketInr,
        highTicketOver2kCount, highTicketOver2kShare, failedShare,
        cancelledAbandonedShare, recentGrowthRate, avgSettlementDelayHours,
        pendingSettlementInr, repeatCustomerFrequency, transactionCount,
        observedDays, highTicketFailedCount, highTicketFailureRate,
        p90TicketInr, pendingSettlementCount, nonUpiVolumeInr,
        0, 0, 0, true,
        0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0);
  }

  public double[] toVector() {
    return new double[] {
        totalVolumeInr,
        monthlyDigitalVolumeInr,
        upiVolumeInr,
        upiCountShare,
        upiValueShare,
        cardOtherShare,
        avgTicketInr,
        medianTicketInr,
        highTicketOver2kCount,
        highTicketOver2kShare,
        failedShare,
        cancelledAbandonedShare,
        recentGrowthRate,
        avgSettlementDelayHours,
        pendingSettlementInr,
        repeatCustomerFrequency
    };
  }

  public Map<String, Double> asFeatureMap() {
    double[] vec = toVector();
    Map<String, Double> map = new LinkedHashMap<>(FEATURE_NAMES.size());
    for (int i = 0; i < FEATURE_NAMES.size(); i++) {
      double v = Double.isFinite(vec[i]) ? vec[i] : 0.0;
      map.put(FEATURE_NAMES.get(i), Math.round(v * 10000.0) / 10000.0);
    }
    return map;
  }

  /**
   * All numeric diagnostics available on this record, keyed by stable snake_case names.
   * Non-numeric state (for example {@code settlementDataObserved}) is intentionally omitted;
   * no value is synthesized for a counter that is not present.
   */
  public Map<String, Number> asDiagnosticMap() {
    Map<String, Number> map = new LinkedHashMap<>();
    map.put("total_volume_inr", totalVolumeInr);
    map.put("monthly_digital_volume_inr", monthlyDigitalVolumeInr);
    map.put("upi_volume_inr", upiVolumeInr);
    map.put("upi_count_share", upiCountShare);
    map.put("upi_value_share", upiValueShare);
    map.put("card_other_share", cardOtherShare);
    map.put("avg_ticket_inr", avgTicketInr);
    map.put("median_ticket_inr", medianTicketInr);
    map.put("high_ticket_over_2k_count", highTicketOver2kCount);
    map.put("high_ticket_over_2k_share", highTicketOver2kShare);
    map.put("failed_share", failedShare);
    map.put("cancelled_abandoned_share", cancelledAbandonedShare);
    map.put("recent_growth_rate", recentGrowthRate);
    map.put("avg_settlement_delay_hours", avgSettlementDelayHours);
    map.put("pending_settlement_inr", pendingSettlementInr);
    map.put("repeat_customer_frequency", repeatCustomerFrequency);
    map.put("transaction_count", transactionCount);
    map.put("observed_days", observedDays);
    map.put("high_ticket_failed_count", highTicketFailedCount);
    map.put("high_ticket_failure_rate", highTicketFailureRate);
    map.put("p90_ticket_inr", p90TicketInr);
    map.put("pending_settlement_count", pendingSettlementCount);
    map.put("non_upi_volume_inr", nonUpiVolumeInr);
    map.put("missing_timestamp_count", missingTimestampCount);
    map.put("missing_settled_at_count", missingSettledAtCount);
    map.put("invalid_amount_count", invalidAmountCount);
    map.put("duplicate_transaction_count", duplicateTransactionCount);
    map.put("recent_tx_count", recentWindowTxCount);
    map.put("prior_tx_count", priorWindowTxCount);
    map.put("recent_success_rate", recentSuccessRate);
    map.put("prior_success_rate", priorSuccessRate);
    map.put("recent_avg_ticket_inr", recentAvgTicketInr);
    map.put("prior_avg_ticket_inr", priorAvgTicketInr);
    map.put("low_ticket_failure_rate", lowTicketFailureRate);
    return map;
  }
}
