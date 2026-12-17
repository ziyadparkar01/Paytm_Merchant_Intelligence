package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.merchantintelligence.dto.EvidenceItem;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.StructuredEvidence;
import com.example.merchantintelligence.ml.MerchantFeatures;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EvidenceTraceabilityServiceTest {

  private final EvidenceTraceabilityService service = new EvidenceTraceabilityService();

  private static MerchantFeatures features() {
    return new MerchantFeatures(
        100000.0, 150000.0, 75000.0, 0.8, 0.75, 0.2, 1000.0, 900.0,
        5.0, 0.25, 0.10, 0.02, 0.05, 60.0, 25000.0, 0.30,
        20, 20, 2, 0.4, 1500.0, 2, 25000.0,
        0, 0, 0, true);
  }

  private static StructuredEvidence evidence() {
    return new StructuredEvidence(
        List.of(
            "Observed 20 valid merchant receipt transaction(s) over 20 day(s), totaling ₹100000 successful volume (estimated 30d run-rate ₹150000).",
            "UPI represents 80.0% of transactions (75.0% of value, ₹75000); non-UPI rails account for 20.0% (₹25000).",
            "Orders >₹2,000: 5 attempt(s) (25.0% of ledger), with 2 failure(s) (40.0% fail rate vs 10.0% on orders <=₹2,000).",
            "Overall gateway fail rate is 10.0%, customer cancel/abandon rate is 2.0%, pending settlement is ₹25000 (60.0h avg settlement), and repeat customer rate is 30.0%.",
            "Estimated monthly UPI volume ₹150000 exceeds ₹1,00,000; modeled 0.30% MDR policy scenario on >₹2,000 UPI volume is ₹450.00/mo."),
        List.of(
            "High-ticket (>₹2,000) failure rate (40.0%) is 30.0 percentage points higher than smaller transactions (10.0%).",
            "Settlement backlog pattern: ₹25000 remains pending across 2 order(s) with 60.0h average clearing time."),
        List.of(
            "Hypothesis (unconfirmed by checkout logs): Elevated failures on orders >₹2,000 may stem from issuer authentication drops.",
            "Note: Offline cash payments were not present in the uploaded digital ledger, so customer switch to cash cannot be concluded."),
        List.of("Maintain Current Zero-MDR UPI Acceptance (Monitor Only)"),
        List.of("30-day volume forecast (conformal model estimate, not guaranteed): ₹120000 (band ₹90000 – ₹150000)."),
        List.of("No causal impact can be proven before post-approval ledger measurement; no external industry benchmarks were fabricated."));
  }

  @Test
  void everyObservedFactHasAMatchingEvidenceItemWithSourcedMetric() {
    StructuredEvidence evidence = evidence();
    List<EvidenceItem> items = service.trace(features(), evidence, Map.of(
        "failed_share", "0.1000", "high_ticket_failure_rate", "0.4000"));

    assertThat(items).hasSizeGreaterThanOrEqualTo(evidence.observedFacts().size());
    for (String fact : evidence.observedFacts()) {
      assertThat(items).anySatisfy(item -> {
        assertThat(item.observedFact()).isEqualTo(fact);
        assertThat(item.metricKey()).isNotBlank();
        assertThat(item.metricValue()).isNotNull();
        assertThat(item.sourceColumns()).isNotEmpty().doesNotContainNull();
        assertThat(item.derivationNote()).isNotBlank();
        assertThat(item.limitation()).isNotBlank();
      });
    }
    assertThatCode(() -> service.assertTraceable(evidence, items)).doesNotThrowAnyException();
  }

  @Test
  void tracedItemsAndJsonContainNoRawCustomerPii() {
    List<EvidenceItem> items = service.trace(features(), evidence(), Map.of());
    String json = service.toJson(items);

    assertThat(json).isNotEqualTo("[]");
    for (String pii : List.of("Ramesh Sharma", "priya@okicici", "+919999999999", "buyer@upi")) {
      assertThat(json).doesNotContain(pii);
      assertThat(items).allSatisfy(item -> {
        assertThat(item.observedFact()).doesNotContain(pii);
        assertThat(item.derivationNote()).doesNotContain(pii);
        assertThat(item.limitation()).doesNotContain(pii);
      });
    }
    assertThat(service.toJson(null)).isEqualTo("[]");
    assertThat(service.toJson(List.of())).isEqualTo("[]");
  }

  @Test
  void assertTraceableFailsOnUntraceableFactAndUnsourcedHedges() {
    StructuredEvidence evidence = evidence();
    List<EvidenceItem> complete = service.trace(features(), evidence, Map.of());
    List<EvidenceItem> incomplete = new ArrayList<>(complete);
    incomplete.remove(0);

    assertThatThrownBy(() -> service.assertTraceable(evidence, incomplete))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Untraceable");
    assertThatThrownBy(() -> service.assertTraceable(evidence, List.of(new EvidenceItem(
        null, "1", evidence.observedFacts().get(0), List.of(), "note", "limitation"))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("metricKey");

    StructuredEvidence unhedged = new StructuredEvidence(
        evidence.observedFacts(), evidence.detectedPatterns(),
        List.of("Customers definitely pay cash instead."), evidence.recommendedActions(),
        evidence.expectedOutcomes(), evidence.limitationsAndUncertainty());
    assertThatThrownBy(() -> service.assertTraceable(unhedged, complete))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void cashClaimGuardRejectsDeterministicClaimAndAcceptsHedges() {
    assertThatThrownBy(() -> service.assertNoUnsupportedCashClaim(
        "Customers switched to cash after the new fee.", false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("unsupported cash claim");
    assertThatThrownBy(() -> service.assertNoUnsupportedCashClaim(
        "Customers paid in cash instead of using UPI.", false))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("unsupported cash claim");

    assertThatCode(() -> service.assertNoUnsupportedCashClaim(
        "Offline cash payments were not present in the uploaded digital ledger; "
            + "a customer switch to cash cannot be concluded from this data.", false))
        .doesNotThrowAnyException();
    assertThatCode(() -> service.assertNoUnsupportedCashClaim(
        "Uploaded records include cash tenders; buyer cash fallback may be occurring.", true))
        .doesNotThrowAnyException();
  }

  @Test
  void engineEmitsDeterministicCashHedgeWhenLedgerHasNoCashEvidence() {
    MerchantIntelligenceEngine engine = new MerchantIntelligenceEngine();
    MerchantFeatures f = features();
    var bundle = engine.analyze(
        f,
        new com.example.merchantintelligence.ml.MlPrediction(
            1, "STABLE_MERCHANT", 1.0, false, 0.1, "HIGH_TICKET_RETENTION", 0.8,
            Map.of(), 120000.0, 90000.0, 150000.0, Map.of(), "Tribuo", "2.1.0",
            "2026-01-01T00:00:00Z", "2026-12-18T00:00:00Z"),
        true, java.math.BigDecimal.valueOf(150000), 5, java.math.BigDecimal.ZERO, 2,
        java.math.BigDecimal.valueOf(50000), java.math.BigDecimal.ZERO, false);

    String limitations = String.join(" ", bundle.structuredEvidence().limitationsAndUncertainty());
    assertThat(limitations).contains(
        "Offline cash payments were not present in the uploaded digital ledger; "
            + "a customer switch to cash cannot be concluded from this data.");
    assertThatCode(() -> service.assertTraceable(
        bundle.structuredEvidence(),
        service.trace(f, bundle.structuredEvidence(), Map.of()))).doesNotThrowAnyException();
  }
}
