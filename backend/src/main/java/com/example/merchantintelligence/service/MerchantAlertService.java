package com.example.merchantintelligence.service;

import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Generates lightweight, deterministic, evidence-backed merchant alerts from persisted
 * transaction batches. Never sends external notifications or claims live Paytm monitoring.
 */
@Service
public class MerchantAlertService {

  public record MerchantAlert(
      String alertKey,
      String severity,
      String title,
      String evidenceSummary,
      String metricKey,
      LocalDateTime evaluatedAt
  ) {
  }

  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final ConsentService consentService;
  private final MerchantFeatureExtractor featureExtractor;

  public MerchantAlertService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor;
  }

  public List<MerchantAlert> evaluateAlerts(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    List<Transaction> collections = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid)
        .stream()
        .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .toList();

    return evaluateLedger(mid, collections);
  }

  static boolean isKnownNonUpi(Transaction tx) {
    String method = tx.getPaymentMethod();
    return method != null && !method.isBlank() && !"UNKNOWN".equalsIgnoreCase(method)
        && !"UPI".equalsIgnoreCase(method);
  }

  List<MerchantAlert> evaluateLedger(String mid, List<Transaction> collections) {
    LocalDateTime now = LocalDateTime.now();
    List<Transaction> reported = collections.stream()
        .filter(t -> !"UNKNOWN".equalsIgnoreCase(t.getStatus()))
        .toList();
    if (reported.size() < DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      return List.of(new MerchantAlert(
          "INSUFFICIENT_BATCH_" + mid,
          "INFO",
          "Upload at least 5 transactions with payment statuses to evaluate operational alerts",
          "Payment status reported for " + reported.size() + " of " + collections.size() + " receipts.",
          "transaction_count",
          now
      ));
    }

    MerchantFeatures f = featureExtractor.extract(reported);
    Map<String, MerchantAlert> deduped = new LinkedHashMap<>();

    // 1. Transaction failure rate spike (prior vs recent half or elevated overall fail rate)
    boolean canCompareFailures = f.priorWindowTxCount() >= 2 && f.recentWindowTxCount() >= 2
        && reported.stream().allMatch(t -> "SUCCESS".equalsIgnoreCase(t.getStatus())
            || "FAILED".equalsIgnoreCase(t.getStatus()));
    double failDeltaPp = canCompareFailures ? (f.priorSuccessRate() - f.recentSuccessRate()) * 100.0 : 0.0;
    double overallFailPct = (f.failedShare() + f.cancelledAbandonedShare()) * 100.0;
    if (failDeltaPp >= 5.0 || overallFailPct >= 12.0) {
      deduped.putIfAbsent("FAILURE_RATE_SPIKE", new MerchantAlert(
          "FAILURE_RATE_SPIKE",
          overallFailPct >= 15.0 || failDeltaPp >= 10.0 ? "HIGH" : "MEDIUM",
          "Transaction failure rate requires review",
          String.format(Locale.ROOT,
              "Observed %.1f%% overall failure/drop rate across %d transactions.",
              overallFailPct, f.transactionCount()) + (canCompareFailures
                  ? String.format(Locale.ROOT, " Failure rate shifted by %+.1f pp.", failDeltaPp) : ""),
          "failed_share",
          now
      ));
    }

    // 2. Settlement delays or pending backlog (only when settlement data exists)
    var pending = ReconciliationService.pendingSettlement(collections);
    Double delay = ReconciliationService.observedDelayHours(collections);
    String timing = delay == null ? "Settlement timing unavailable."
        : String.format(Locale.ROOT, "Measured settlement delay averages %.1fh.", delay);
    if (pending.netAmount().doubleValue() >= 5000.0 || (delay != null && delay >= 36.0)) {
      deduped.putIfAbsent("SETTLEMENT_DELAY", new MerchantAlert(
          "SETTLEMENT_DELAY",
          pending.netAmount().doubleValue() >= 20000.0 || (delay != null && delay >= 48.0) ? "HIGH" : "MEDIUM",
          "Settlement delays or pending payouts require attention",
          String.format(Locale.ROOT,
              "Pending settlement after recorded fees is ₹%.2f across %d order(s). %s",
              pending.netAmount(), pending.count(), timing),
          delay != null && delay >= 36.0 ? "avg_settlement_delay_hours" : "pending_settlement_inr",
          now
      ));
    }

    // 3. Payment-method distribution opportunity (high non-UPI share)
    double nonUpiShare = (double) collections.stream().filter(MerchantAlertService::isKnownNonUpi).count()
        / collections.size();
    if (nonUpiShare >= 0.35) {
      deduped.putIfAbsent("PAYMENT_MIX_SHIFT", new MerchantAlert(
          "PAYMENT_MIX_SHIFT",
          "MEDIUM",
          "High non-UPI payment share detected",
          String.format(Locale.ROOT,
              "Identified non-UPI methods account for %.1f%% of transactions.", nonUpiShare * 100.0),
          "card_other_share",
          now
      ));
    }

    // 4. High-ticket (>₹2,000) friction
    if (f.highTicketOver2kCount() >= 3 && f.highTicketOver2kCount() < f.transactionCount()
        && (f.highTicketFailureRate() - f.lowTicketFailureRate()) >= 0.10) {
      deduped.putIfAbsent("HIGH_TICKET_FRICTION", new MerchantAlert(
          "HIGH_TICKET_FRICTION",
          "HIGH",
          "High-ticket (>₹2,000) failure rate exceeds smaller orders",
          String.format(Locale.ROOT,
              "Orders >₹2,000 failed %.1f%% of the time (%d failed) vs %.1f%% on <=₹2,000 orders.",
              f.highTicketFailureRate() * 100.0, f.highTicketFailedCount(), f.lowTicketFailureRate() * 100.0),
          "high_ticket_failure_rate",
          now
      ));
    }

    if (deduped.isEmpty()) {
      deduped.put("NO_ACTION_REQUIRED", new MerchantAlert(
          "NO_ACTION_REQUIRED",
          "LOW",
          "No significant action required",
          String.format(Locale.ROOT,
              "Observed %.1f%% failure rate across %d transactions with reported statuses. %s",
              overallFailPct, f.transactionCount(), timing),
          "healthy_baseline",
          now
      ));
    }

    return new ArrayList<>(deduped.values());
  }

}
