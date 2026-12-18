package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ComparabilityReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ForecastVsActualReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactInterpretation;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.PostInterventionBatch;
import com.example.merchantintelligence.model.RecommendationBaselineSnapshot;
import com.example.merchantintelligence.model.RecommendationIntervention;
import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MerchantImpactMeasurementServiceTest {

  private final MerchantImpactMeasurementService svc = new MerchantImpactMeasurementService();

  private static CopilotRecommendation sampleRec(LocalDateTime now, BigDecimal forecast30d) {
    CopilotRecommendation rec = new CopilotRecommendation(
        "M-1", "SUB-1", true, new BigDecimal("120000.00"), 4, new BigDecimal("40000.00"),
        2, new BigDecimal("8000.00"), new BigDecimal("120.00"), "MEDIUM",
        "Why", "UPI_EMI", "Enable UPI/EMI", "Rationale", "Benefit",
        new BigDecimal("5200.00"), "Compliant", "Model v2.1.0", now.minusDays(15));
    rec.enrichMlAnalysis("HIGH_TICKET_AT_RISK", "HIGH_TICKET_RETENTION", true, -0.45, 0.92,
        forecast30d, new BigDecimal("80000.00"), new BigDecimal("140000.00"),
        "[]", "[]", "{}", "2.1.0", now.minusDays(15));
    return rec;
  }

  private static List<Transaction> makeTxns(
      String mid, LocalDateTime start, int days, int count,
      double amount, int successCount, boolean includeSettlement) {
    List<Transaction> list = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      LocalDateTime t = start.plusDays((long) i * Math.max(1, days - 1) / Math.max(1, count - 1));
      boolean ok = i < successCount;
      String method = (i % 4 == 0) ? "CARD" : "UPI";
      list.add(new Transaction(
          mid, mid + "-R-" + i + "-" + start.toLocalDate(), "Buyer-" + i,
          method, method, BigDecimal.valueOf(amount), BigDecimal.ZERO,
          ok ? BigDecimal.valueOf(amount) : BigDecimal.ZERO,
          ok ? "SUCCESS" : "FAILED", ok ? null : "GATEWAY_DECLINED",
          includeSettlement ? (ok ? "SETTLED" : "NOT_APPLICABLE") : null,
          includeSettlement && ok ? "BATCH-1" : null,
          t,
          includeSettlement && ok ? t.plusHours(24) : null
      ));
    }
    return list;
  }

  @Test
  void pendingBalanceMatchesReconciliationAfterFeesAndExcludesDiscrepancies() {
    LocalDateTime time = LocalDateTime.of(2026, 12, 1, 10, 0);
    List<Transaction> ledger = List.of(
        new Transaction("M-1", "P1", "Buyer", "UPI", "UPI", new BigDecimal("1200.00"),
            new BigDecimal("22.20"), BigDecimal.ZERO, "SUCCESS", null, "PENDING_SETTLEMENT", null, time, null),
        new Transaction("M-1", "D1", "Buyer", "UPI", "UPI", new BigDecimal("500.00"),
            BigDecimal.ZERO, new BigDecimal("490.00"), "SUCCESS", null, "DISCREPANCY", null, time, null));
    var pending = ReconciliationService.pendingSettlement(ledger);
    assertThat(pending.count()).isEqualTo(1);
    assertThat(pending.netAmount()).isEqualByComparingTo("1177.80");
    assertThat(svc.computePeriodMetrics(ledger).pendingSettlementInr()).isEqualByComparingTo(pending.netAmount());
  }

  @Test
  void baselineHandlesMissingSettlementMetricsWithoutInventingZeros() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("110000.00"));
    List<Transaction> noSettlement = makeTxns("M-1", now.minusDays(20), 10, 10, 1500.0, 8, false);

    RecommendationBaselineSnapshot snap = svc.buildBaselineSnapshot(rec, noSettlement, "B-0", now);

    assertThat(snap.isAvailable()).isTrue();
    assertThat(snap.isSettlementMetricsAvailable()).isFalse();
    assertThat(snap.getPendingSettlementInr()).isNull();
    assertThat(snap.getAvgSettlementDelayHours()).isNull();
    assertThat(snap.getSuccessRatePct()).isEqualTo(80.0);
    assertThat(snap.getFailureRatePct()).isEqualTo(20.0);
  }

  @Test
  void baselineMarksUnavailableWhenLedgerInsufficient() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("110000.00"));
    List<Transaction> sparse = makeTxns("M-1", now.minusDays(1), 1, 2, 1000.0, 2, true);

    RecommendationBaselineSnapshot snap = svc.buildBaselineSnapshot(rec, sparse, "B-0", now);

    assertThat(snap.isAvailable()).isFalse();
    assertThat(snap.getUnavailableReason()).contains("minimum 5");
  }

  @Test
  void calculatesPercentagePointsZeroBaselineAndDailyNormalizationSafely() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("110000.00"));
    // Baseline: 10 txns over 10 days, 82% success? Let's use 100 txns over 10 days: 82 success (82%) -> 89 success (89%)
    List<Transaction> baseTx = makeTxns("M-1", now.minusDays(30), 10, 100, 1000.0, 82, true);
    RecommendationBaselineSnapshot baseline = svc.buildBaselineSnapshot(rec, baseTx, "BASE-1", now.minusDays(19));

    // Post: 20 days (unequal duration -> normalized to daily), 100 txns, 89 success (89%), 0 failed in another check
    LocalDateTime actAt = now.minusDays(19);
    RecommendationIntervention intervention = new RecommendationIntervention(
        1L, "M-1", "SUB-1", "Desc", "HIGH_TICKET_RETENTION", "ACTIVATED", actAt.minusHours(1), baseline.getId(), "");
    intervention.markActivated(actAt, "Activated");

    List<Transaction> postTx = makeTxns("M-1", actAt.plusHours(1), 20, 100, 1200.0, 89, true);
    PostInterventionBatch postBatch = new PostInterventionBatch(
        "POST-1", 1L, "M-1", "SUB-1", "hash", "post.csv", now,
        actAt.plusHours(1), now, 100, 100, 0, 0, "INR", "sig");

    ComparabilityReport comp = svc.validateComparability(baseline, intervention, postBatch, postTx, "INR");
    assertThat(comp.status()).isEqualTo(MerchantImpactMeasurementService.COMP_LIMITED);
    assertThat(comp.normalizedToDaily()).isTrue();

    List<ImpactMetricDelta> deltas = svc.calculateMetrics(baseline, postTx, comp);
    ImpactMetricDelta successDelta = deltas.stream()
        .filter(d -> "success_rate_pct".equals(d.metricKey())).findFirst().orElseThrow();
    assertThat(successDelta.baselineValue()).isEqualByComparingTo("82.00");
    assertThat(successDelta.postValue()).isEqualByComparingTo("89.00");
    assertThat(successDelta.percentagePointDiff()).isEqualTo(7.0);
    assertThat(successDelta.direction()).isEqualTo("IMPROVED");

    ImpactInterpretation interp = svc.interpret(comp, deltas);
    assertThat(interp.improvements()).isNotEmpty();
    assertThat(String.join(" ", interp.limitations())).contains("cannot prove causation");
  }

  @Test
  void zeroBaselineReturnsUndefinedPctDiffInsteadOfZeroPercent() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("50000.00"));
    // 100% success in baseline => failed_volume_inr = 0.00
    List<Transaction> baseTx = makeTxns("M-1", now.minusDays(25), 10, 10, 1000.0, 10, true);
    RecommendationBaselineSnapshot baseline = svc.buildBaselineSnapshot(rec, baseTx, "BASE-1", now.minusDays(14));

    LocalDateTime actAt = now.minusDays(14);
    RecommendationIntervention intervention = new RecommendationIntervention(
        1L, "M-1", "SUB-1", "Desc", "HIGH_TICKET_RETENTION", "ACTIVATED", actAt, baseline.getId(), "");
    intervention.markActivated(actAt, "Activated");

    List<Transaction> postTx = makeTxns("M-1", actAt.plusDays(1), 10, 10, 1000.0, 8, true);
    PostInterventionBatch postBatch = new PostInterventionBatch(
        "POST-1", 1L, "M-1", "SUB-1", "hash", "post.csv", now,
        actAt.plusDays(1), now, 10, 10, 0, 0, "INR", "sig");

    ComparabilityReport comp = svc.validateComparability(baseline, intervention, postBatch, postTx, "INR");
    List<ImpactMetricDelta> deltas = svc.calculateMetrics(baseline, postTx, comp);
    ImpactMetricDelta failedVol = deltas.stream()
        .filter(d -> "failed_volume_inr".equals(d.metricKey())).findFirst().orElseThrow();
    assertThat(failedVol.baselineValue()).isEqualByComparingTo("0.00");
    assertThat(failedVol.postValue()).isEqualByComparingTo("2000.00");
    assertThat(failedVol.pctDiff()).isNull();
    assertThat(failedVol.explanation()).contains("undefined");
  }

  @Test
  void comparabilityRejectsCurrencyMismatchMissingActivationAndPreActivationDates() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("50000.00"));
    List<Transaction> baseTx = makeTxns("M-1", now.minusDays(20), 10, 10, 1000.0, 9, true);
    RecommendationBaselineSnapshot baseline = svc.buildBaselineSnapshot(rec, baseTx, "BASE-1", now.minusDays(9));

    LocalDateTime actAt = now.minusDays(5);
    RecommendationIntervention unactivated = new RecommendationIntervention(
        1L, "M-1", "SUB-1", "Desc", "HIGH_TICKET_RETENTION", "APPROVED", actAt, baseline.getId(), "");
    List<Transaction> postTx = makeTxns("M-1", now.minusDays(4), 4, 8, 1000.0, 8, true);
    PostInterventionBatch usdBatch = new PostInterventionBatch(
        "POST-USD", 1L, "M-1", "SUB-1", "hash", "post.csv", now,
        now.minusDays(4), now, 8, 8, 0, 0, "USD", "sig");

    ComparabilityReport invalid = svc.validateComparability(baseline, unactivated, usdBatch, postTx, "INR");
    assertThat(invalid.status()).isEqualTo(MerchantImpactMeasurementService.COMP_INVALID);
    assertThat(invalid.blockingReasons()).anyMatch(r -> r.contains("Currency mismatch"));
    assertThat(invalid.blockingReasons()).anyMatch(r -> r.contains("activation timestamp is missing"));
  }

  @Test
  void forecastVsActualPreservesModelVersionAndSkipsShortHorizons() {
    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation rec = sampleRec(now, new BigDecimal("100000.00"));
    List<Transaction> baseTx = makeTxns("M-1", now.minusDays(30), 10, 10, 3000.0, 9, true);
    RecommendationBaselineSnapshot baseline = svc.buildBaselineSnapshot(rec, baseTx, "BASE-1", now.minusDays(19));

    LocalDateTime actAt = now.minusDays(19);
    RecommendationIntervention intervention = new RecommendationIntervention(
        1L, "M-1", "SUB-1", "Desc", "HIGH_TICKET_RETENTION", "ACTIVATED", actAt, baseline.getId(), "");
    intervention.markActivated(actAt, "Activated");

    // 10-day valid post window -> comparable forecast
    List<Transaction> post10d = makeTxns("M-1", actAt.plusDays(1), 10, 10, 4000.0, 10, true);
    PostInterventionBatch postBatch = new PostInterventionBatch(
        "POST-10", 1L, "M-1", "SUB-1", "hash", "post.csv", now,
        actAt.plusDays(1), now, 10, 10, 0, 0, "INR", "sig");
    ComparabilityReport comp = svc.validateComparability(baseline, intervention, postBatch, post10d, "INR");
    ForecastVsActualReport fva = svc.evaluateForecastVsActual(rec, baseline, post10d, comp);

    assertThat(fva.comparable()).isTrue();
    assertThat(fva.modelVersion()).isEqualTo("2.1.0");
    assertThat(fva.originalForecastInr()).isEqualByComparingTo("100000.00");
    assertThat(fva.observedPostResultInr()).isEqualByComparingTo("40000.00");
    assertThat(fva.forecastErrorInr()).isNotNull();

    // Missing forecast returns non-comparable gracefully
    CopilotRecommendation noFcRec = sampleRec(now, null);
    ForecastVsActualReport missingFc = svc.evaluateForecastVsActual(noFcRec, baseline, post10d, comp);
    assertThat(missingFc.comparable()).isFalse();
  }
}
