package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.CaptureHold;
import com.example.merchantintelligence.dto.PaymentMixPayload.FailureGroup;
import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Runs on the same main receipt ledger as payment mix and report export. */
final class CaptureHoldAnalysis {
  private static final BigDecimal THRESHOLD = BigDecimal.valueOf(DecisionThresholds.HIGH_TICKET_INR);
  private CaptureHoldAnalysis() {}

  static CaptureHold summarize(List<Transaction> collections) {
    Group capture = new Group();
    Group hold = new Group();
    Group unknown = new Group();
    boolean synthetic = false;
    for (Transaction tx : collections) {
      synthetic |= tx.isPanelSample() || (tx.getMerchantId() != null && tx.getMerchantId().startsWith("SYNTH_"));
      if (!"FAILED".equalsIgnoreCase(tx.getStatus()) || tx.getAmount() == null
          || tx.getAmount().compareTo(THRESHOLD) <= 0) continue;
      switch (PaymentProvider.parseExplicit(tx.getPaymentProvider())) {
        case PAYTM -> hold.add(tx);
        case UNKNOWN -> unknown.add(tx);
        default -> capture.add(tx);
      }
    }
    return new CaptureHold(THRESHOLD, capture.snapshot(), hold.snapshot(), unknown.snapshot(),
        capture.count + hold.count + unknown.count, capture.amount.add(hold.amount).add(unknown.amount), synthetic);
  }

  private static final class Group {
    private long count, timeouts, limits;
    private BigDecimal amount = BigDecimal.ZERO.setScale(2);
    private final Map<String, Long> flows = new TreeMap<>();

    void add(Transaction tx) {
      count++;
      amount = amount.add(tx.getAmount());
      String reason = tx.getFailureReason();
      if (reason != null) {
        switch (reason.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_')) {
          case "BANK_TIMEOUT" -> timeouts++;
          case "UPI_LIMIT_EXCEEDED" -> limits++;
        }
      }
      flows.merge(PaymentFlow.parseExplicit(tx.getPaymentFlow()).name(), 1L, Long::sum);
    }

    FailureGroup snapshot() {
      return new FailureGroup(count, amount, timeouts, limits, Collections.unmodifiableMap(flows));
    }
  }
}
