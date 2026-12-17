package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.EvidenceItem;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.StructuredEvidence;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Builds source-traceable {@link EvidenceItem}s for every observed fact (and detected pattern)
 * emitted by the decision engine, and validates that the structured evidence can be defended
 * without fabricating benchmarks, causal claims, raw PII, or unsupported cash conclusions.
 *
 * <p>The engine emits only PII-free aggregate text; this service never reads raw transaction
 * rows, so no customer name, phone, email, or VPA can enter an evidence item.
 */
@Service
public class EvidenceTraceabilityService {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  /**
   * Creates one evidence item per observed fact and one per detected pattern, using deterministic
   * keyword-to-metric rules and feature/ledger-derived values.
   */
  public List<EvidenceItem> trace(
      MerchantFeatures features,
      StructuredEvidence evidence,
      Map<String, String> ledgerMetricValues) {

    List<EvidenceItem> items = new ArrayList<>();
    if (evidence == null) {
      return items;
    }
    Map<String, String> values = ledgerMetricValues == null ? Map.of() : ledgerMetricValues;

    for (String fact : safeList(evidence.observedFacts())) {
      items.add(toItem(fact, features, values));
    }
    for (String pattern : safeList(evidence.detectedPatterns())) {
      items.add(toItem(pattern, features, values));
    }
    return items;
  }

  /** Enforces that every observed fact is backed by an item and that all text is hedged/sourced. */
  public void assertTraceable(StructuredEvidence evidence, List<EvidenceItem> items) {
    if (evidence == null) {
      throw new IllegalStateException("Structured evidence is missing; nothing can be traced.");
    }
    if (items != null) {
      for (EvidenceItem item : items) {
        if (item == null) {
          throw new IllegalStateException("Evidence item is null.");
        }
        if (item.metricKey() == null || item.metricKey().isBlank()) {
          throw new IllegalStateException("Evidence item has no metricKey: " + item.observedFact());
        }
        if (item.sourceColumns() == null || item.sourceColumns().isEmpty()) {
          throw new IllegalStateException("Evidence item has no sourceColumns: " + item.observedFact());
        }
      }
    }
    for (String fact : safeList(evidence.observedFacts())) {
      boolean traced = items != null && items.stream().anyMatch(item ->
          item != null && fact != null && fact.equals(item.observedFact()));
      if (!traced) {
        throw new IllegalStateException("Untraceable observed fact (no evidence item): " + fact);
      }
    }
    for (String explanation : safeList(evidence.possibleExplanations())) {
      if (!isAcceptableExplanation(explanation)) {
        throw new IllegalStateException(
            "Possible explanation is not hedged as a hypothesis/note: " + explanation);
      }
      assertNoUnsupportedCashClaim(explanation, false);
    }
    boolean hasDisclaimer = safeList(evidence.limitationsAndUncertainty()).stream()
        .anyMatch(EvidenceTraceabilityService::isNoCausalOrNoGuaranteeSentence);
    if (!hasDisclaimer) {
      throw new IllegalStateException(
          "Limitations must include an explicit no-causal or no-guarantee sentence.");
    }
  }

  /** Delegates the cash-claim screen to the single compliance authority. */
  public void assertNoUnsupportedCashClaim(String text, boolean cashEvidencePresent) {
    ComplianceGuardrail.assertNoUnsupportedCashClaim(text, cashEvidencePresent);
  }

  /** Serializes trace items; never propagates a serialization failure. */
  public String toJson(List<EvidenceItem> items) {
    if (items == null || items.isEmpty()) {
      return "[]";
    }
    try {
      return OBJECT_MAPPER.writeValueAsString(items);
    } catch (JsonProcessingException | RuntimeException ex) {
      return "[]";
    }
  }

  private static EvidenceItem toItem(
      String fact, MerchantFeatures f, Map<String, String> values) {
    String text = fact == null ? "" : fact.toLowerCase(Locale.ROOT);
    TraceRule rule;

    if (text.contains("fail") && (text.contains("high-ticket") || text.contains("high ticket")
        || text.contains("₹2,000") || text.contains("2000"))) {
      rule = new TraceRule("highTicketFailureRate",
          value(values, "high_ticket_failure_rate", "highTicketFailureRate",
              f == null ? 0.0 : f.highTicketFailureRate()),
          List.of("amount", "payment_method", "status", "failure_reason"),
          "count(FAILED && amount>2000)/count(amount>2000)",
          "No issuer/auth logs; explanation is a hypothesis.");
    } else if (text.contains("mdr") || text.contains("1,00,000")) {
      rule = new TraceRule("monthlyUpiVolume",
          value(values, "monthly_upi_volume", "monthlyUpiVolume",
              f == null ? 0.0 : f.monthlyDigitalVolumeInr()),
          List.of("payment_method", "amount", "status", "transaction_time"),
          "max(sum(amount where payment_method='UPI' and status='SUCCESS' in trailing 30 days), "
              + "max calendar-month UPI sum); MDR amount is a modeled 0.30% scenario",
          "No acquirer MDR invoice; the 0.30% rate is a scenario, not a charged fee.");
    } else if (text.contains("fail") || text.contains("declin")) {
      rule = new TraceRule("failedShare",
          value(values, "failed_share", "failedShare", f == null ? 0.0 : f.failedShare()),
          List.of("amount", "status", "failure_reason"),
          "count(FAILED with non-abandon reason)/count(valid transactions)",
          "No issuer/auth logs; failure_reason is a ledger label only.");
    } else if (text.contains("settle") || text.contains("backlog") || text.contains("payout")
        || text.contains("clearing")) {
      boolean pendingFocus = text.contains("pending") || text.contains("backlog");
      rule = new TraceRule(pendingFocus ? "pendingSettlementInr" : "avgSettlementDelayHours",
          value(values,
              pendingFocus ? "pending_settlement_inr" : "avg_settlement_delay_hours",
              pendingFocus ? "pendingSettlementInr" : "avgSettlementDelayHours",
              f == null ? 0.0 : (pendingFocus
                  ? f.pendingSettlementInr() : f.avgSettlementDelayHours())),
          List.of("settled_at", "settlement_status", "settled_amount"),
          "sum(amount where settlement_status IN ('PENDING_SETTLEMENT','DISCREPANCY')); "
              + "avg(settled_at - transaction_time) over settled rows",
          "No bank confirmation beyond settled_at.");
    } else if (text.contains("cancel") || text.contains("abandon")) {
      rule = new TraceRule("cancelledAbandonedShare",
          value(values, "cancelled_abandoned_share", "cancelledAbandonedShare",
              f == null ? 0.0 : f.cancelledAbandonedShare()),
          List.of("status", "failure_reason"),
          "count(FAILED with CANCEL/ABANDON/EXPIRED reason)/count(valid transactions)",
          "No checkout/session logs; abandonment is inferred from ledger failure_reason only.");
    } else if (text.contains("repeat")) {
      rule = new TraceRule("repeatCustomerFrequency",
          value(values, "repeat_customer_frequency", "repeatCustomerFrequency",
              f == null ? 0.0 : f.repeatCustomerFrequency()),
          List.of("customer_label_hash"),
          "count(salted-hash customer labels seen more than once)/count(valid transactions); "
              + "raw labels are discarded",
          "No identity join available; no raw names, phones, emails, or VPAs are retained.");
    } else if (text.contains("upi") || text.contains("payment-mix") || text.contains("non-upi")) {
      rule = new TraceRule("upiCountShare",
          value(values, "upi_count_share", "upiCountShare", f == null ? 0.0 : f.upiCountShare()),
          List.of("payment_method", "amount"),
          "count(payment_method='UPI')/count(valid transactions); value share = sum(UPI amount)/sum(amount)",
          "No card-network or issuer data; payment_method is a ledger label only.");
    } else if (text.contains("tribuo") || text.contains("cluster") || text.contains("opportunity")
        || text.contains("anomaly") || text.contains("confidence")) {
      rule = new TraceRule("mlOpportunityConfidence",
          valueOrLiteral(values, "ml_opportunity_confidence", "mlOpportunityConfidence",
              "not numerically derivable from ledger counters"),
          List.of("amount", "status", "transaction_time"),
          "Model output from the synthetic Tribuo ensemble, not a direct ledger aggregate",
          "No live merchant cohort labels; cluster assignment comes from synthetic training cohorts.");
    } else if (text.contains("volume") || text.contains("run-rate") || text.contains("transaction")
        || text.contains("txn") || text.contains("order")) {
      rule = new TraceRule("totalVolumeInr",
          value(values, "total_volume_inr", "totalVolumeInr", f == null ? 0.0 : f.totalVolumeInr()),
          List.of("amount", "status", "transaction_time"),
          "sum(amount where status='SUCCESS') over the uploaded window; 30d run-rate scales windows >=7 days",
          "No acquiring-bank or offline cash data; only uploaded digital ledger volume is observable.");
    } else {
      rule = new TraceRule("transactionCount",
          value(values, "transaction_count", "transactionCount",
              f == null ? 0 : f.transactionCount()),
          List.of("amount", "status", "transaction_time"),
          "count(valid positive-amount rows in the uploaded ledger)",
          "No external ledger or bank export; counts cover only uploaded rows.");
    }

    return new EvidenceItem(
        rule.metricKey(),
        rule.metricValue(),
        fact,
        rule.sourceColumns(),
        rule.derivationNote(),
        rule.limitation());
  }

  private record TraceRule(
      String metricKey,
      String metricValue,
      List<String> sourceColumns,
      String derivationNote,
      String limitation) {
  }

  private static String value(
      Map<String, String> values, String snakeKey, String camelKey, double fallback) {
    String explicit = valueOrLiteral(values, snakeKey, camelKey, null);
    return explicit != null ? explicit : String.format(Locale.ROOT, "%.4f", fallback);
  }

  private static String value(
      Map<String, String> values, String snakeKey, String camelKey, int fallback) {
    String explicit = valueOrLiteral(values, snakeKey, camelKey, null);
    return explicit != null ? explicit : Integer.toString(fallback);
  }

  private static String valueOrLiteral(
      Map<String, String> values, String snakeKey, String camelKey, String fallback) {
    String explicit = values.get(snakeKey);
    if (explicit == null || explicit.isBlank()) {
      explicit = values.get(camelKey);
    }
    return explicit == null || explicit.isBlank() ? fallback : explicit;
  }

  private static List<String> safeList(List<String> values) {
    return values == null ? List.of() : values;
  }

  private static boolean isAcceptableExplanation(String text) {
    if (text == null || text.isBlank()) {
      return false;
    }
    String normalized = text.trim().toLowerCase(Locale.ROOT);
    return normalized.startsWith("hypothesis")
        || normalized.startsWith("note:")
        || normalized.contains("may")
        || normalized.contains("possible")
        || normalized.contains("cannot be concluded");
  }

  private static boolean isNoCausalOrNoGuaranteeSentence(String text) {
    if (text == null) {
      return false;
    }
    String normalized = text.toLowerCase(Locale.ROOT);
    return normalized.contains("no causal")
        || normalized.contains("cannot be proven")
        || normalized.contains("not proven")
        || normalized.contains("not guaranteed")
        || normalized.contains("no guarantee");
  }
}
