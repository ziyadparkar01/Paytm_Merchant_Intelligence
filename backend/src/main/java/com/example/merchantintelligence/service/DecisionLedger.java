package com.example.merchantintelligence.service;

import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.service.CopilotService.LedgerMetrics;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Both decision paths use the same trailing window for exposure, failed value and reason counts. */
record DecisionLedger(LedgerMetrics metrics, Failures failures, boolean cashEvidence) {
  private static final BigDecimal TICKET = BigDecimal.valueOf(DecisionThresholds.HIGH_TICKET_INR);
  private static final BigDecimal MONTHLY_MIN = BigDecimal.valueOf(DecisionThresholds.ELIGIBILITY_MONTHLY_MIN_INR);
  private static final BigDecimal MDR = BigDecimal.valueOf(DecisionThresholds.MDR_SCENARIO_RATE);

  static boolean isCollection(Transaction tx) {
    return tx != null && !PaymentMixAnalyticsService.isConsumerOutgoing(tx);
  }

  static boolean hasCashEvidence(List<Transaction> collections) {
    return collections.stream().anyMatch(t -> upper(t.getPaymentMethod()).contains("CASH")
        || upper(t.getPaymentChannel()).contains("CASH"));
  }

  static DecisionLedger from(List<Transaction> collections) {
    LocalDate latest = collections.stream().map(Transaction::getTransactionTime)
        .filter(Objects::nonNull).map(LocalDateTime::toLocalDate)
        .max(LocalDate::compareTo).orElse(LocalDate.EPOCH);
    LocalDate start = latest.minusDays(29);
    BigDecimal monthly = BigDecimal.ZERO;
    BigDecimal exposure = BigDecimal.ZERO;
    BigDecimal failed = BigDecimal.ZERO;
    long largeCount = 0, failedCount = 0, timeouts = 0, limits = 0, qr = 0;
    for (Transaction tx : collections) {
      BigDecimal amount = tx.getAmount();
      if (tx.getTransactionTime() == null || tx.getTransactionTime().toLocalDate().isBefore(start)
          || amount == null || amount.signum() <= 0
          || !("UPI".equalsIgnoreCase(tx.getPaymentMethod()) || upper(tx.getPaymentChannel()).contains("UPI"))) {
        continue;
      }
      boolean large = amount.compareTo(TICKET) > 0;
      if ("SUCCESS".equalsIgnoreCase(tx.getStatus())) {
        monthly = monthly.add(amount);
        if (large) {
          exposure = exposure.add(amount);
          largeCount++;
        }
      } else if (large && "FAILED".equalsIgnoreCase(tx.getStatus())) {
        failed = failed.add(amount);
        failedCount++;
        if (PaymentFlow.parseExplicit(tx.getPaymentFlow()) == PaymentFlow.QR) qr++;
        // Never echo arbitrary free text from the ledger into advice.
        switch (upper(tx.getFailureReason()).replace(' ', '_').replace('-', '_')) {
          case "BANK_TIMEOUT" -> timeouts++;
          case "UPI_LIMIT_EXCEEDED" -> limits++;
        }
      }
    }
    monthly = monthly.setScale(2, RoundingMode.HALF_UP);
    exposure = exposure.setScale(2, RoundingMode.HALF_UP);
    boolean eligible = monthly.compareTo(MONTHLY_MIN) >= 0;
    BigDecimal cost = eligible ? exposure.multiply(MDR) : BigDecimal.ZERO;
    LedgerMetrics metrics = new LedgerMetrics(monthly, eligible, largeCount, exposure, exposure,
        failedCount, failed.setScale(2, RoundingMode.HALF_UP), cost.setScale(2, RoundingMode.HALF_UP));
    return new DecisionLedger(metrics, new Failures(failedCount, timeouts, limits, qr), hasCashEvidence(collections));
  }

  private static String upper(String value) {
    return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
  }

  record Failures(long count, long timeouts, long limits, long qr) {
    String evidence() {
      List<String> reasons = new ArrayList<>();
      if (timeouts > 0) reasons.add(timeouts + " BANK_TIMEOUT");
      if (limits > 0) reasons.add(limits + " UPI_LIMIT_EXCEEDED");
      long other = count - timeouts - limits;
      if (other > 0) reasons.add(other + " other or unspecified");
      if (count == 0) return "No failed UPI attempts above ₹2,000 in the last 30 ledger days.";
      return count + " failed UPI attempts above ₹2,000 in the last 30 ledger days"
          + (qr > 0 ? " (" + qr + " QR)" : "") + " — " + String.join(", ", reasons) + ".";
    }

    String title() {
      if (timeouts > 0) return "Investigate bank timeouts and check payment status before retries";
      if (limits > 0) return "Review EMI or card eligibility for UPI limit failures only";
      return "Review high-ticket payment records";
    }

    String advice() {
      List<String> steps = new ArrayList<>();
      if (timeouts > 0) {
        steps.add("Investigate bank timeouts with the provider. Check payment status before retrying to avoid duplicate debits.");
      }
      if (limits > 0) {
        steps.add("Only for UPI limit failures, check EMI or card eligibility, fees and customer consent.");
      }
      if (count == 0) return "Review checkout and provider logs before drawing conclusions about payment failures.";
      if (count > timeouts + limits) {
        steps.add("Review checkout logs before attributing any other failures to a specific cause.");
      }
      return String.join(" ", steps);
    }
  }
}
