package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.PostInterventionBatch;
import com.example.merchantintelligence.model.RecommendationBaselineSnapshot;
import com.example.merchantintelligence.model.RecommendationIntervention;
import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ForecastComparisonTest {
  private static final LocalDateTime AT = LocalDateTime.of(2026, 1, 15, 12, 0);
  private final MerchantImpactMeasurementService service = new MerchantImpactMeasurementService();
  private final CopilotRecommendation rec = new CopilotRecommendation(
      "M", "owner", true, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO,
      "LOW", "why", "action", "title", "reason", "benefit", BigDecimal.ZERO, "ok", "ML", AT);
  private final RecommendationBaselineSnapshot baseline;
  private final RecommendationIntervention action = new RecommendationIntervention(
      1L, "M", "owner", "action", "category", "APPROVED", AT, null, "");
  private final PostInterventionBatch batch = new PostInterventionBatch(
      "POST", 1L, "M", "owner", "hash", "post.csv", AT.plusDays(31),
      AT.plusDays(1), AT.plusDays(30), 30, 30, 0, 0, "INR", "sig");

  ForecastComparisonTest() {
    rec.enrichMlAnalysis("segment", "category", false, 0, 0.9, BigDecimal.valueOf(3600),
        BigDecimal.valueOf(2800), BigDecimal.valueOf(4000), "[]", "[]", "{}", "2.1.0", AT);
    baseline = service.buildBaselineSnapshot(rec, ledger("B", -10, 10, 100, false), "BASE", AT);
    action.markActivated(AT, "active");
  }

  private List<Transaction> ledger(String prefix, int offset, int days, int daily, boolean settled) {
    return IntStream.range(0, days).mapToObj(i -> new Transaction("M", prefix + i, "buyer",
        "UPI", "UPI", BigDecimal.valueOf(daily), BigDecimal.ZERO, BigDecimal.ZERO, "SUCCESS", null,
        settled ? "SETTLED" : null, null, AT.plusDays(offset + i).minusMinutes(i), null)).toList();
  }

  @ParameterizedTest
  @CsvSource({"120, ML was closer", "100, baseline was closer", "110, errors were equal"})
  void comparesBothForecastsOnOneTarget(int daily, String outcome) {
    var post = ledger("P", 1, 30, daily, false);
    var comp = service.validateComparability(baseline, action, batch, post, "INR");
    var report = service.evaluateForecastVsActual(rec, baseline, post, comp);
    assertThat(report.comparable()).isTrue();
    assertThat(report.explanation()).contains("₹3000.00", outcome, "cannot establish");
    assertThat(report.uncertaintyNote()).contains("synthetic").doesNotContain("proxy");
    assertThat(report.forecastErrorInr()).isEqualByComparingTo(BigDecimal.valueOf(30L * daily - 3600));
  }

  @Test
  void normalizesEvenSmallDurationDifferencesAndDisclosesSimulations() {
    var post = ledger("SIM-POST-", 1, 11, 120, false);
    var comp = service.validateComparability(baseline, action, batch, post, "INR");
    assertThat(comp.normalizedToDaily()).isTrue();
    var metrics = service.calculateMetrics(baseline, post, comp);
    assertThat(metrics.get(0).unit()).isEqualTo("INR/day");
    assertThat(metrics.get(0).absoluteDiff()).isEqualByComparingTo("20");
    var report = service.evaluateForecastVsActual(rec, baseline, post, comp);
    assertThat(report.observedPostResultInr()).isEqualByComparingTo("1320");
    assertThat(report.baselineToPostChangeInr()).isEqualByComparingTo("600");
    assertThat(report.explanation()).contains("Synthetic simulation", "absolute error ₹0.00", "absolute error ₹600.00");
    assertThat(report.uncertaintyNote()).contains("proxy");
    assertThat(service.interpret(comp, metrics).overallHeadline()).startsWith("Synthetic simulation");
  }

  @Test
  void missingSettlementsOnlyLimitComparisonWhenAsymmetric() {
    var post = ledger("P", 1, 10, 100, false);
    var comp = service.validateComparability(baseline, action, batch, post, "INR");
    assertThat(comp.status()).isEqualTo("VALID");
    assertThat(service.calculateMetrics(baseline, post, comp))
        .filteredOn(d -> d.metricKey().contains("settlement")).hasSize(2)
        .allMatch(d -> !d.available() && d.absoluteDiff() == null);
    assertThat(service.validateComparability(baseline, action, batch, ledger("P", 1, 10, 100, true), "INR")
        .status()).isEqualTo("LIMITED_COMPARABILITY");
  }

  @ParameterizedTest
  @CsvSource({"-2, 10, INVALID_COMPARISON", "1, 6, LIMITED_COMPARABILITY", "1, 3, INSUFFICIENT_DATA"})
  void omitsErrorsAndChangesForOverlappingOrShortWindows(int offset, int days, String status) {
    var post = ledger("P", offset, days, 100, false);
    var comp = service.validateComparability(baseline, action, batch, post, "INR");
    assertThat(comp.status()).isEqualTo(status);
    var report = service.evaluateForecastVsActual(rec, baseline, post, comp);
    assertThat(report.comparable()).isFalse();
    assertThat(report.forecastErrorInr()).isNull();
    assertThat(report.baselineToPostChangeInr()).isNull();
  }
}
