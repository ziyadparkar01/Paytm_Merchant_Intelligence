package com.example.merchantintelligence.service;

import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CaptureHoldAnalysisTest {
  @Test
  void isolatesUnknownProvidersExcludesDebitsAndIgnoresSuccessfulAndThresholdPayments() {
    var report = new PaymentMixAnalyticsService(null, null, null).analyzeTransactions("M", List.of(
        row("2000.01", "FAILED", "UPI", "unknown"),
        row("3000", "FAILED", "UPI_DEBIT", "PAYTM"),
        row("2000", "FAILED", "UPI", "OTHER_PROCESSOR"),
        row("7000", "SUCCESS", "UPI", "PAYTM"),
        row("2300", "FAILED", "CARD", "OTHER_PROCESSOR")));
    var split = report.captureHold();
    assertThat(split.failedCount()).isEqualTo(2L);
    assertThat(split.failedAmountInr()).isEqualByComparingTo("4300.01");
    assertThat(split.hold().count()).isZero();
    assertThat(split.capture().count()).isOne();
    assertThat(split.unclassified().flowCounts()).containsEntry("UNKNOWN", 1L);
    assertThat(report.paytmPaymentSharePct()).isEqualTo(100.0);
  }

  private Transaction row(String value, String status, String channel, String provider) {
    Transaction tx = new Transaction("M", "ID-" + value, "Buyer", "UPI", channel,
        new BigDecimal(value), BigDecimal.ZERO, null, status, null, null, null,
        LocalDateTime.of(2026, 12, 1, 10, 0), null);
    tx.setPaymentProvider(provider);
    return tx;
  }
}
