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
        .filter(t -> !isConsumerOutgoing(t))
        .toList();

    LocalDateTime now = LocalDateTime.now();
    if (collections.size() < DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      return List.of(new MerchantAlert(
          "INSUFFICIENT_BATCH_" + mid,
          "INFO",
          "Upload at least 5 transactions to evaluate operational alerts",
          "Observed " + collections.size() + " receipt transaction(s) in workspace " + mid + ".",
          "transaction_count",
          now
      ));
    }

    MerchantFeatures f = featureExtractor.extract(collections);
    Map<String, MerchantAlert> deduped = new LinkedHashMap<>();

    // 1. Transaction failure rate spike (prior vs recent half or elevated overall fail rate)
    double failDeltaPp = (f.priorWindowTxCount() >= 2 && f.recentWindowTxCount() >= 2)
        ? ((1.0 - f.recentSuccessRate()) - (1.0 - f.priorSuccessRate())) * 100.0
        : 0.0;
    double overallFailPct = (f.failedShare() + f.cancelledAbandonedShare()) * 100.0;
    if (failDeltaPp >= 5.0 || overallFailPct >= 12.0) {
      deduped.putIfAbsent("FAILURE_RATE_SPIKE", new MerchantAlert(
          "FAILURE_RATE_SPIKE",
          overallFailPct >= 15.0 || failDeltaPp >= 10.0 ? "HIGH" : "MEDIUM",
          "Transaction failure rate requires review",
          String.format(Locale.ROOT,
              "Observed %.1f%% overall failure/drop rate across %d transactions (recent-vs-prior failure shift: %+.1f pp).",
              overallFailPct, f.transactionCount(), failDeltaPp),
          "failed_share",
          now
      ));
    }

    // 2. Settlement delays or pending backlog (only when settlement data exists)
    if (f.settlementDataObserved() && (f.pendingSettlementInr() >= 5000.0 || f.avgSettlementDelayHours() >= 36.0)) {
      deduped.putIfAbsent("SETTLEMENT_DELAY", new MerchantAlert(
          "SETTLEMENT_DELAY",
          f.pendingSettlementInr() >= 20000.0 || f.avgSettlementDelayHours() >= 48.0 ? "HIGH" : "MEDIUM",
          "Settlement delays or pending payouts require attention",
          String.format(Locale.ROOT,
              "Observed ₹%.0f pending settlement across %.0f order(s) with %.1fh average clearing time.",
              f.pendingSettlementInr(), f.pendingSettlementCount(), f.avgSettlementDelayHours()),
          "avg_settlement_delay_hours",
          now
      ));
    }

    // 3. Payment-method distribution opportunity (high non-UPI share)
    if (f.cardOtherShare() >= 0.35) {
      deduped.putIfAbsent("PAYMENT_MIX_SHIFT", new MerchantAlert(
          "PAYMENT_MIX_SHIFT",
          "MEDIUM",
          "High non-UPI payment share detected",
          String.format(Locale.ROOT,
              "Non-UPI rails (Cards/NetBanking/Wallet) account for %.1f%% of transactions (₹%.0f non-UPI volume).",
              f.cardOtherShare() * 100.0, f.nonUpiVolumeInr()),
          "card_other_share",
          now
      ));
    }

    // 4. High-ticket (>₹2,000) friction
    if (f.highTicketOver2kCount() >= 3 && (f.highTicketFailureRate() - f.lowTicketFailureRate()) >= 0.10) {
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
              "Observed %.1f%% failure rate, %.1f%% UPI share, and %.1fh avg settlement across %d transactions.",
              overallFailPct, f.upiCountShare() * 100.0, f.avgSettlementDelayHours(), f.transactionCount()),
          "healthy_baseline",
          now
      ));
    }

    return new ArrayList<>(deduped.values());
  }

  private boolean isConsumerOutgoing(Transaction t) {
    if (t.getPaymentChannel() == null) return false;
    String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
    return ch.endsWith("_PAID") || ch.endsWith("_DEBIT");
  }
}
