package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.ReconciliationResponse;
import com.example.merchantintelligence.dto.ReconciliationResponse.ReconciliationException;
import com.example.merchantintelligence.dto.ReconciliationResponse.SettlementBatch;
import com.example.merchantintelligence.dto.ReconciliationResponse.SettlementSummary;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Organizes successful transactions into settlement summaries, batch views,
 * and unmatched/discrepancy exception queues.
 */
@Service
public class ReconciliationService {

  private static final String STATUS_SUCCESS = "SUCCESS";
  private static final String SETTLEMENT_SETTLED = "SETTLED";
  private static final String SETTLEMENT_PENDING = "PENDING_SETTLEMENT";
  private static final String SETTLEMENT_UNMATCHED = "UNMATCHED";
  private static final String SETTLEMENT_DISCREPANCY = "DISCREPANCY";

  private final TransactionRepository repo;

  public ReconciliationService(TransactionRepository repo) {
    this.repo = repo;
  }

  public ReconciliationResponse getReconciliationReport() {
    return getReconciliationReport(Transaction.DEFAULT_DEMO_MERCHANT_ID);
  }

  record PendingSettlement(long count, BigDecimal netAmount) {}

  static PendingSettlement pendingSettlement(List<Transaction> ledger) {
    long count = 0;
    BigDecimal amount = BigDecimal.ZERO;
    for (Transaction tx : ledger) {
      if (tx.awaitingSettlement() && !PaymentMixAnalyticsService.isConsumerOutgoing(tx)) {
        count++;
        amount = amount.add(tx.pendingNetAmount());
      }
    }
    return new PendingSettlement(count, amount);
  }

  // The ML feature includes pending ages and a fallback. Neither is a measured payout delay.
  static Double observedDelayHours(List<Transaction> ledger) {
    var average = ledger.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .filter(t -> !t.awaitingSettlement() && !SETTLEMENT_UNMATCHED.equalsIgnoreCase(t.getSettlementStatus()))
        .filter(t -> t.getTransactionTime() != null && t.getSettledAt() != null
            && !t.getSettledAt().isBefore(t.getTransactionTime()))
        .mapToDouble(t -> Duration.between(t.getTransactionTime(), t.getSettledAt()).toSeconds() / 3600.0)
        .average();
    return average.isPresent() ? average.getAsDouble() : null;
  }

  public ReconciliationResponse getReconciliationReport(String merchantId) {
    String mid = (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();
    List<Transaction> successful =
        repo.findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeDesc(mid, STATUS_SUCCESS).stream()
            .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
            .toList();

    long settledCount = countBySettlement(successful, SETTLEMENT_SETTLED);
    var pending = pendingSettlement(successful);
    long unmatchedCount = countBySettlement(successful, SETTLEMENT_UNMATCHED);
    long discrepancyCount = countBySettlement(successful, SETTLEMENT_DISCREPANCY);

    BigDecimal grossTotal = sum(successful, Transaction::getAmount);
    BigDecimal totalFees = sum(successful, t -> safe(t.getFeeAmount()));
    BigDecimal expectedNet = grossTotal.subtract(totalFees).setScale(2, RoundingMode.HALF_UP);
    BigDecimal actualSettled = sum(successful, t -> safe(t.getSettledAmount()));

    BigDecimal unmatchedAmount = successful.stream()
        .filter(t -> SETTLEMENT_UNMATCHED.equalsIgnoreCase(t.getSettlementStatus()))
        .map(this::expectedNetFor)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    BigDecimal discrepancyGap = successful.stream()
        .filter(t -> SETTLEMENT_DISCREPANCY.equalsIgnoreCase(t.getSettlementStatus()))
        .filter(t -> t.getSettledAmount() != null && t.getFeeAmount() != null)
        .map(t -> expectedNetFor(t).subtract(t.getSettledAmount()))
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    // The API displays settledCount out of totalSuccessfulCount, including unreported payouts.
    double reconciledRate = successful.isEmpty()
        ? 0.0
        : Math.round(settledCount * 1000.0 / successful.size()) / 10.0;

    SettlementSummary summary = new SettlementSummary(
        successful.size(),
        settledCount,
        pending.count(),
        unmatchedCount,
        discrepancyCount,
        grossTotal,
        totalFees,
        expectedNet,
        actualSettled,
        pending.netAmount(),
        unmatchedAmount,
        discrepancyGap,
        reconciledRate
    );

    List<SettlementBatch> batches = buildBatches(successful);
    List<ReconciliationException> exceptions = buildExceptions(successful);

    return new ReconciliationResponse(summary, batches, exceptions);
  }

  private List<SettlementBatch> buildBatches(List<Transaction> successful) {
    Map<String, List<Transaction>> byBatch = successful.stream()
        .filter(t -> t.getSettlementBatchId() != null && !t.getSettlementBatchId().isBlank())
        .collect(Collectors.groupingBy(Transaction::getSettlementBatchId));

    return byBatch.entrySet().stream()
        .map(entry -> {
          List<Transaction> items = entry.getValue();
          BigDecimal gross = sum(items, Transaction::getAmount);
          BigDecimal fees = sum(items, t -> safe(t.getFeeAmount()));
          BigDecimal settled = sum(items, t -> safe(t.getSettledAmount()));
          long discrepancies = countBySettlement(items, SETTLEMENT_DISCREPANCY);
          LocalDateTime settledAt = items.stream()
              .map(Transaction::getSettledAt)
              .filter(Objects::nonNull)
              .max(LocalDateTime::compareTo)
              .orElse(null);

          return new SettlementBatch(
              entry.getKey(),
              items.size(),
              gross,
              fees,
              settled,
              discrepancies,
              settledAt
          );
        })
        .sorted(Comparator.comparing(SettlementBatch::batchId).reversed())
        .limit(12)
        .toList();
  }

  private List<ReconciliationException> buildExceptions(List<Transaction> successful) {
    return successful.stream()
        .filter(t -> isExceptionStatus(t.getSettlementStatus()))
        .map(t -> {
          BigDecimal gross = safe(t.getAmount());
          BigDecimal fee = safe(t.getFeeAmount());
          BigDecimal expectedNet = gross.subtract(fee).setScale(2, RoundingMode.HALF_UP);
          BigDecimal actual = t.getSettledAmount();
          BigDecimal variance = actual == null || t.getFeeAmount() == null
              ? null : expectedNet.subtract(actual).setScale(2, RoundingMode.HALF_UP);

          return new ReconciliationException(
              t.getReferenceId(),
              t.getCustomerLabel(),
              t.getPaymentChannel() != null ? t.getPaymentChannel() : t.getPaymentMethod(),
              t.getSettlementStatus(),
              t.getSettlementBatchId(),
              gross,
              t.getFeeAmount(),
              expectedNet,
              actual,
              variance,
              t.getTransactionTime()
          );
        })
        .toList();
  }

  private boolean isExceptionStatus(String status) {
    return SETTLEMENT_DISCREPANCY.equalsIgnoreCase(status)
        || SETTLEMENT_UNMATCHED.equalsIgnoreCase(status)
        || SETTLEMENT_PENDING.equalsIgnoreCase(status);
  }

  private long countBySettlement(List<Transaction> items, String status) {
    return items.stream()
        .filter(t -> status.equalsIgnoreCase(t.getSettlementStatus()))
        .count();
  }

  private BigDecimal expectedNetFor(Transaction tx) {
    return safe(tx.getAmount()).subtract(safe(tx.getFeeAmount())).setScale(2, RoundingMode.HALF_UP);
  }

  private BigDecimal sum(List<Transaction> items, java.util.function.Function<Transaction, BigDecimal> fn) {
    return items.stream()
        .map(fn)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);
  }

  private BigDecimal safe(BigDecimal value) {
    return value == null ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP) : value;
  }
}
