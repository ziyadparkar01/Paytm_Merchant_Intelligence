package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationAlternative;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.PredictionReliability;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MerchantIntelligenceEngineTest {

  private final MerchantIntelligenceEngine engine = new MerchantIntelligenceEngine();

  private static MerchantFeatures features(
      int txns, int days, double monthlyDigital, double upiVolume, double upiCountShare,
      double cardOtherShare, double failedShare, double htCount, int htFailed,
      double htFailRate, double pendingInr, double avgDelay) {
    return new MerchantFeatures(
        monthlyDigital, monthlyDigital, upiVolume, upiCountShare,
        upiCountShare, cardOtherShare, 1000.0, 900.0,
        htCount, txns == 0 ? 0.0 : htCount / txns, failedShare, 0.02, 0.05,
        avgDelay, pendingInr, 0.30,
        txns, days, htFailed, htFailRate, 1500.0, 2, monthlyDigital - upiVolume,
        0, 0, 0, true);
  }

  private static MlPrediction prediction(String opportunity) {
    return new MlPrediction(
        1, "STABLE_MERCHANT", 1.0, false, 0.1, opportunity, 0.8, Map.of(),
        120000.0, 90000.0, 150000.0, Map.of(), "Tribuo", "2.1.0",
        "2026-01-01T00:00:00Z", "2026-12-18T00:00:00Z");
  }

  private static MlPrediction prediction(
      String opportunity, PredictionReliability reliability, boolean ood, boolean anomalous) {
    return new MlPrediction(
        1, ood ? "OUT_OF_DISTRIBUTION" : "STABLE_MERCHANT", ood ? 6.0 : 1.0,
        anomalous, anomalous ? 0.9 : 0.1, opportunity, 0.8, Map.of(),
        120000.0, 90000.0, 150000.0, Map.of(), "Tribuo", "2.1.0",
        "2026-01-01T00:00:00Z", "2026-12-18T00:00:00Z",
        reliability, List.of(), 0.8, 0.2, ood ? 6.0 : 1.0, ood);
  }

  private MerchantIntelligenceEngine.IntelligenceBundle run(
      MerchantFeatures f, MlPrediction p, boolean eligibleAbove1L, BigDecimal monthlyUpi,
      long largeUpiCount, long atRiskCount, BigDecimal atRiskVolume, boolean cashEvidence) {
    return engine.analyze(f, p, eligibleAbove1L, monthlyUpi, largeUpiCount,
        BigDecimal.ZERO, atRiskCount, atRiskVolume, BigDecimal.ZERO, cashEvidence);
  }

  @Test
  void producesAllSixOutcomeCategoriesWithoutCollapsingInsufficientDataIntoNoAction() {
    MerchantIntelligenceEngine.IntelligenceBundle highTicket = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION"), true, BigDecimal.valueOf(200000), 10, 4,
        BigDecimal.valueOf(100000), false);
    MerchantIntelligenceEngine.IntelligenceBundle settlement = run(
        features(30, 25, 150000, 100000, 0.8, 0.2, 0.03, 0, 0, 0.0, 25000, 60),
        prediction("SETTLEMENT_RECONCILIATION_OPT"), false, BigDecimal.valueOf(60000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle credit = run(
        features(30, 25, 150000, 90000, 0.65, 0.35, 0.05, 0, 0, 0.0, 0, 10),
        prediction("UPI_GROWTH_ENGAGEMENT"), false, BigDecimal.valueOf(50000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle stable = run(
        features(50, 30, 300000, 250000, 0.9, 0.1, 0.02, 0, 0, 0.02, 1000, 12),
        prediction("STABLE_HEALTHY_ACCEPTANCE"), false, BigDecimal.valueOf(50000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle noAction = run(
        features(50, 30, 300000, 250000, 0.9, 0.1, 0.02, 0, 0, 0.02, 1000, 12),
        prediction("NO_SIGNAL"), false, BigDecimal.valueOf(50000), 0, 0, BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle insufficient = run(
        features(3, 1, 1000, 800, 0.8, 0.2, 0.0, 0, 0, 0.0, 0, 24),
        prediction("INSUFFICIENT_DATA", PredictionReliability.INSUFFICIENT_DATA, false, false),
        false, BigDecimal.valueOf(800), 0, 0, BigDecimal.ZERO, false);

    assertThat(highTicket.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_HIGH_TICKET);
    assertThat(settlement.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_SETTLEMENT);
    assertThat(credit.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_UPI_GROWTH);
    assertThat(stable.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_STABLE);
    assertThat(stable.selected().recommendedAction()).isEqualTo("STABLE_HEALTHY_ACCEPTANCE");
    assertThat(noAction.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_NO_ACTION);
    assertThat(insufficient.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_INSUFFICIENT);
    assertThat(insufficient.selected().recommendedAction()).isEqualTo("INSUFFICIENT_DATA");
    assertThat(insufficient.selected().recommendationCategory())
        .isNotEqualTo(noAction.selected().recommendationCategory());
  }

  @Test
  void dataQualityReportsAllStatusesAndReliabilityLabels() {
    MerchantFeatures good = features(50, 30, 300000, 250000, 0.9, 0.1, 0.02, 0, 0, 0.02, 0, 12);
    MerchantFeatures attentive = features(8, 5, 60000, 50000, 0.8, 0.2, 0.05, 0, 0, 0.0, 0, 12);
    MerchantFeatures sparse = features(3, 1, 1000, 800, 0.8, 0.2, 0.0, 0, 0, 0.0, 0, 24);

    var goodReport = engine.assessDataQuality(good, prediction("STABLE_HEALTHY_ACCEPTANCE"), false);
    var attentiveReport = engine.assessDataQuality(attentive, prediction("NO_SIGNAL"), false);
    var insufficientReport = engine.assessDataQuality(
        sparse, prediction("INSUFFICIENT_DATA", PredictionReliability.INSUFFICIENT_DATA, false, false), false);
    var lowConfidenceReport = engine.assessDataQuality(
        good, prediction("NO_SIGNAL", PredictionReliability.LOW_CONFIDENCE, false, false), false);
    var unsupportedReport = engine.assessDataQuality(
        good, prediction("NO_SIGNAL", PredictionReliability.UNSUPPORTED_PROFILE, true, false), false);

    assertThat(goodReport.dataQualityStatus()).isEqualTo(MerchantIntelligenceEngine.QUALITY_GOOD);
    assertThat(goodReport.modelReliability()).isEqualTo(PredictionReliability.VALID.name());
    assertThat(attentiveReport.dataQualityStatus())
        .isEqualTo(MerchantIntelligenceEngine.QUALITY_NEEDS_ATTENTION);
    assertThat(insufficientReport.dataQualityStatus())
        .isEqualTo(MerchantIntelligenceEngine.QUALITY_INSUFFICIENT);
    assertThat(insufficientReport.modelReliability())
        .isEqualTo(PredictionReliability.INSUFFICIENT_DATA.name());
    assertThat(lowConfidenceReport.modelReliability())
        .isEqualTo(PredictionReliability.LOW_CONFIDENCE.name());
    assertThat(unsupportedReport.modelReliability())
        .isEqualTo(PredictionReliability.UNSUPPORTED_PROFILE.name());
    assertThat(unsupportedReport.dataQualityStatus())
        .isEqualTo(MerchantIntelligenceEngine.QUALITY_NEEDS_ATTENTION);
  }

  @Test
  void outOfDistributionForcesNoActionAndKeepsAnomalyFlagFalse() {
    MlPrediction ood = prediction("HIGH_TICKET_RETENTION",
        PredictionReliability.UNSUPPORTED_PROFILE, true, false);
    MerchantIntelligenceEngine.IntelligenceBundle bundle = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        ood, true, BigDecimal.valueOf(200000), 10, 4, BigDecimal.valueOf(100000), false);

    assertThat(ood.anomalous()).isFalse();
    assertThat(ood.outOfDistribution()).isTrue();
    assertThat(bundle.selected().recommendationCategory())
        .isEqualTo(MerchantIntelligenceEngine.CAT_NO_ACTION);
    assertThat(bundle.comparison().preferredRationale()).contains("Out-of-distribution");
    assertThat(bundle.dataQuality().impactSummary().toString()).contains("NO_ACTION");
  }

  @Test
  void comparisonHasExactlySixCompleteAlternativesAndNamesTheWinner() {
    MerchantIntelligenceEngine.IntelligenceBundle bundle = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION"), true, BigDecimal.valueOf(200000), 10, 4,
        BigDecimal.valueOf(100000), false);

    List<RecommendationAlternative> alternatives = bundle.comparison().alternatives();
    assertThat(alternatives).hasSize(6);
    assertThat(alternatives).extracting(RecommendationAlternative::recommendationCategory)
        .containsExactlyInAnyOrder(
            MerchantIntelligenceEngine.CAT_HIGH_TICKET,
            MerchantIntelligenceEngine.CAT_SETTLEMENT,
            MerchantIntelligenceEngine.CAT_UPI_GROWTH,
            MerchantIntelligenceEngine.CAT_STABLE,
            MerchantIntelligenceEngine.CAT_NO_ACTION,
            MerchantIntelligenceEngine.CAT_INSUFFICIENT);
    assertThat(alternatives).allSatisfy(alternative -> {
      assertThat(alternative.eligibilityRequirements()).isNotNull();
      assertThat(alternative.supportingEvidence()).isNotNull();
      assertThat(alternative.expectedBenefit()).isNotNull();
      assertThat(alternative.possibleTradeOffs()).isNotNull();
      assertThat(alternative.risks()).isNotNull();
      assertThat(alternative.dataConfidence()).isNotNull();
    });
    assertThat(alternatives).filteredOn(RecommendationAlternative::recommended).hasSize(1);
    assertThat(bundle.comparison().preferredRationale())
        .contains(bundle.selected().recommendationCategory());
    assertThat(bundle.selected().supportingEvidence())
        .isEqualTo(alternatives.stream().filter(RecommendationAlternative::recommended)
            .findFirst().orElseThrow().supportingEvidence());
  }

  @Test
  void riskMatrixCapsHighRiskAndDowngradesItUnderLowConfidence() {
    MerchantIntelligenceEngine.IntelligenceBundle high = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION", PredictionReliability.VALID, false, true),
        true, BigDecimal.valueOf(200000), 10, 4, BigDecimal.valueOf(100000), false);
    MerchantIntelligenceEngine.IntelligenceBundle downgraded = run(
        features(8, 5, 60000, 50000, 0.8, 0.2, 0.10, 4, 2, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION", PredictionReliability.VALID, false, true),
        true, BigDecimal.valueOf(200000), 4, 2, BigDecimal.valueOf(20000), false);
    MerchantIntelligenceEngine.IntelligenceBundle settlement = run(
        features(30, 25, 150000, 100000, 0.8, 0.2, 0.03, 0, 0, 0.0, 25000, 60),
        prediction("SETTLEMENT_RECONCILIATION_OPT"), false, BigDecimal.valueOf(60000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle stable = run(
        features(50, 30, 300000, 250000, 0.9, 0.1, 0.02, 0, 0, 0.02, 1000, 12),
        prediction("STABLE_HEALTHY_ACCEPTANCE"), false, BigDecimal.valueOf(50000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle insufficient = run(
        features(3, 1, 1000, 800, 0.8, 0.2, 0.0, 0, 0, 0.0, 0, 24),
        prediction("INSUFFICIENT_DATA", PredictionReliability.INSUFFICIENT_DATA, false, false),
        false, BigDecimal.valueOf(800), 0, 0, BigDecimal.ZERO, false);

    assertThat(high.selected().riskLevel()).isEqualTo("HIGH");
    assertThat(downgraded.selected().riskLevel()).isEqualTo("MEDIUM");
    assertThat(settlement.selected().riskLevel()).isEqualTo("MEDIUM");
    assertThat(stable.selected().riskLevel()).isEqualTo("LOW");
    assertThat(insufficient.selected().riskLevel()).isEqualTo("LOW");
  }

  @Test
  void benefitFormulasUseOnlyLedgerObservedInputs() {
    BigDecimal highTicket = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION"), true, BigDecimal.valueOf(200000), 10, 4,
        BigDecimal.valueOf(100000), false).selected().projectedRetainedMonthlyInr();
    BigDecimal settlement = run(
        features(30, 25, 150000, 100000, 0.8, 0.2, 0.03, 0, 0, 0.0, 25000, 60),
        prediction("SETTLEMENT_RECONCILIATION_OPT"), false, BigDecimal.valueOf(60000), 0, 0,
        BigDecimal.ZERO, false).selected().projectedRetainedMonthlyInr();
    BigDecimal credit = run(
        features(30, 25, 150000, 90000, 0.65, 0.35, 0.05, 0, 0, 0.0, 0, 10),
        prediction("UPI_GROWTH_ENGAGEMENT"), false, BigDecimal.valueOf(50000), 0, 0,
        BigDecimal.ZERO, false).selected().projectedRetainedMonthlyInr();
    BigDecimal stable = run(
        features(50, 30, 300000, 250000, 0.9, 0.1, 0.02, 0, 0, 0.02, 1000, 12),
        prediction("STABLE_HEALTHY_ACCEPTANCE"), false, BigDecimal.valueOf(50000), 0, 0,
        BigDecimal.ZERO, false).selected().projectedRetainedMonthlyInr();

    assertThat(highTicket).isEqualByComparingTo("65000.00"); // 100000 * 0.65
    assertThat(settlement).isEqualByComparingTo("21250.00"); // 25000 * 0.85
    assertThat(credit).isEqualByComparingTo("7200.00"); // (150000 - 90000) * 0.12
    assertThat(stable).isEqualByComparingTo("0.00");
  }

  @Test
  void benefitSummaryDisclosesConservativeBaseAndOptimisticScenarios() {
    String benefit = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION"), true, BigDecimal.valueOf(200000), 10, 4,
        BigDecimal.valueOf(100000), false).selected().benefitSummary();
    assertThat(benefit).contains(
        "conservative ₹25000.00", "base ₹50000.00", "optimistic ₹65000.00",
        "none of these is a forecast");
    assertThat(MerchantIntelligenceEngine.benefitAssumption(MerchantIntelligenceEngine.CAT_HIGH_TICKET))
        .contains("25% conservative", "50% base", "65%", "Hypothetical");
    assertThat(MerchantIntelligenceEngine.benefitAssumption(MerchantIntelligenceEngine.CAT_SETTLEMENT))
        .contains("50% conservative", "70% base", "85% optimistic");
    assertThat(MerchantIntelligenceEngine.benefitAssumption(MerchantIntelligenceEngine.CAT_UPI_GROWTH))
        .contains("6% conservative", "10% base", "12% optimistic");
  }

  @Test
  void noFabricatedBenchmarksGuaranteesOrUnsupportedCashClaims() {
    MerchantIntelligenceEngine.IntelligenceBundle bundle = run(
        features(30, 25, 500000, 300000, 0.8, 0.2, 0.10, 10, 4, 0.4, 0, 12),
        prediction("HIGH_TICKET_RETENTION"), true, BigDecimal.valueOf(200000), 10, 4,
        BigDecimal.valueOf(100000), false);
    var evidence = bundle.structuredEvidence();
    String joined = String.join(" ", evidence.observedFacts())
        + " " + String.join(" ", evidence.detectedPatterns())
        + " " + String.join(" ", evidence.possibleExplanations())
        + " " + String.join(" ", evidence.expectedOutcomes())
        + " " + String.join(" ", evidence.limitationsAndUncertainty())
        + " " + bundle.comparison().preferredRationale()
        + " " + bundle.selected().whySummary();

    assertThat(joined).doesNotContain("peer average").doesNotContain("customers switched to cash");
    // Retained disclaimers are the only permitted occurrences of these words.
    assertThat(joined).contains("no external industry benchmarks were fabricated");
    assertThat(joined.replace("not guaranteed", "")
        .replace("no external industry benchmarks were fabricated", ""))
        .doesNotContain("guaranteed")
        .doesNotContain("industry benchmark");
    assertThat(String.join(" ", evidence.limitationsAndUncertainty()))
        .contains("a customer switch to cash cannot be concluded from this data");
  }

  @Test
  void disclosesPeakMonthFallbackInObservedFactsAndEligibility() {
    MerchantFeatures peakBased = features(60, 60, 200000, 140000, 0.7, 0.3, 0.05, 0, 0, 0.0, 0, 12);
    MerchantIntelligenceEngine.IntelligenceBundle flagged = run(
        peakBased, prediction("NO_SIGNAL"), true, BigDecimal.valueOf(150000), 0, 0,
        BigDecimal.ZERO, false);
    MerchantIntelligenceEngine.IntelligenceBundle trailing = run(
        peakBased, prediction("NO_SIGNAL"), false, BigDecimal.valueOf(60000), 0, 0,
        BigDecimal.ZERO, false);

    String disclosure = "Eligibility uses a past peak month, not the latest 30 days.";
    assertThat(String.join(" ", flagged.structuredEvidence().observedFacts())).contains(disclosure);
    assertThat(flagged.selected().eligibilityRequirements()).contains(disclosure);
    assertThat(flagged.comparison().alternatives())
        .allSatisfy(a -> assertThat(a.eligibilityRequirements()).contains(disclosure));
    assertThat(String.join(" ", trailing.structuredEvidence().observedFacts()))
        .doesNotContain(disclosure);
    assertThat(trailing.selected().eligibilityRequirements()).doesNotContain(disclosure);
  }

  @Test
  void diagnosticMapExposesAllCountersWithStableSnakeCaseKeys() {
    Map<String, Number> diagnostics = features(30, 25, 150000, 100000, 0.8, 0.2, 0.05, 4, 2, 0.5, 5000, 40)
        .asDiagnosticMap();

    assertThat(diagnostics).containsKeys(
        "transaction_count", "observed_days", "total_volume_inr", "upi_count_share",
        "upi_value_share", "high_ticket_over_2k_count", "high_ticket_failed_count",
        "high_ticket_failure_rate", "low_ticket_failure_rate", "failed_share",
        "cancelled_abandoned_share", "avg_ticket_inr", "median_ticket_inr", "p90_ticket_inr",
        "avg_settlement_delay_hours", "pending_settlement_inr", "pending_settlement_count",
        "missing_timestamp_count", "missing_settled_at_count", "invalid_amount_count",
        "duplicate_transaction_count", "recent_tx_count", "prior_tx_count",
        "repeat_customer_frequency");
    assertThat(diagnostics).doesNotContainKey("settlementDataObserved");
    assertThat(diagnostics.get("transaction_count")).isEqualTo(30);
    assertThat(diagnostics.get("high_ticket_failed_count")).isEqualTo(2);
  }
}
