package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.MerchantOpportunityScore;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMethodStat;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.PredictionReliability;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Deterministic, transparent commercial and operational opportunity scoring
 * (0-100 heuristic score, explicitly NOT an ML probability) derived from
 * PaymentMixReport, MerchantFeatures, and optional Tribuo ML cohort context.
 */
@Service
public class MerchantOpportunityScoringService {

  public static final String SCORING_METHODOLOGY = "DETERMINISTIC_HEURISTIC_V1";
  public static final String CALCULATION_VERSION = "5.0.0";

  public static final String CLASS_INSUFFICIENT_PROVIDER_DATA = "INSUFFICIENT_PROVIDER_DATA";
  public static final String CLASS_PAYMENT_FAILURE_OPPORTUNITY = "PAYMENT_FAILURE_OPPORTUNITY";
  public static final String CLASS_HIGH_TICKET_ACCEPTANCE_OPPORTUNITY = "HIGH_TICKET_ACCEPTANCE_OPPORTUNITY";
  public static final String CLASS_LOW_PAYTM_SHARE_OPPORTUNITY = "LOW_PAYTM_SHARE_OPPORTUNITY";
  public static final String CLASS_HIGH_CARD_OPPORTUNITY = "HIGH_CARD_OPPORTUNITY";
  public static final String CLASS_HIGH_UPI_VOLUME = "HIGH_UPI_VOLUME";
  public static final String CLASS_HIGH_PAYTM_SHARE_RETENTION = "HIGH_PAYTM_SHARE_RETENTION";
  public static final String CLASS_HEALTHY_PAYMENT_MIX = "HEALTHY_PAYMENT_MIX";

  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final ConsentService consentService;
  private final PaymentMixAnalyticsService paymentMixAnalyticsService;
  private final MerchantFeatureExtractor featureExtractor;
  private final MlModelRegistry mlModelRegistry;

  public MerchantOpportunityScoringService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      ConsentService consentService,
      PaymentMixAnalyticsService paymentMixAnalyticsService,
      MerchantFeatureExtractor featureExtractor) {
    this(txRepo, userRepo, consentService, paymentMixAnalyticsService, featureExtractor, null);
  }

  @Autowired
  public MerchantOpportunityScoringService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      ConsentService consentService,
      PaymentMixAnalyticsService paymentMixAnalyticsService,
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.consentService = consentService;
    this.paymentMixAnalyticsService = paymentMixAnalyticsService;
    this.featureExtractor = featureExtractor;
    this.mlModelRegistry = mlModelRegistry;
  }

  public MerchantOpportunityScore scoreForOwner(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    List<Transaction> raw = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    List<Transaction> collections = raw.stream()
        .filter(t -> t != null && !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .toList();

    PaymentMixReport mix = paymentMixAnalyticsService.analyzeTransactions(mid, collections);
    MerchantFeatures features = featureExtractor.extract(collections);
    MlPrediction mlPrediction = null;
    if (mlModelRegistry != null
        && mlModelRegistry.isReady()
        && features.transactionCount() >= DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      try {
        mlPrediction = mlModelRegistry.predict(features);
      } catch (RuntimeException ignored) {
        mlPrediction = null;
      }
    }
    return score(mix, features, mlPrediction);
  }

  public MerchantOpportunityScore score(
      PaymentMixReport mix,
      MerchantFeatures features,
      MlPrediction mlPrediction) {
    String merchantId = mix != null ? mix.merchantId() : Transaction.DEFAULT_DEMO_MERCHANT_ID;
    long totalTxns = mix != null ? mix.totalVolumeCount() : 0L;
    double coveragePct = mix != null ? mix.providerValueCoveragePct() : 0.0;
    Double paytmSharePct = mix != null ? mix.paytmPaymentSharePct() : null;
    double eligibleValueInr = (mix != null && mix.eligibleValueInr() != null)
        ? mix.eligibleValueInr().doubleValue()
        : 0.0;

    List<String> missingData = collectMissingData(mix, features, mlPrediction);
    String reliability = determineReliability(totalTxns, coveragePct, mlPrediction);
    String mlSegmentRef = mlPrediction != null ? mlPrediction.merchantSegment() : null;

    double overallFailPct = computeOverallFailurePct(mix, features);
    double cardSharePct = methodValueSharePct(mix, "CARD");
    double upiSharePct = methodValueSharePct(mix, "UPI");
    double upiValueInr = methodValueInr(mix, "UPI");
    double highTicketCount = features != null ? features.highTicketOver2kCount() : 0.0;
    double highTicketFailPct = features != null ? features.highTicketFailureRate() * 100.0 : 0.0;
    double lowTicketFailPct = features != null ? features.lowTicketFailureRate() * 100.0 : 0.0;
    boolean hasDecliningPaytmAlert = mix != null && mix.alerts() != null
        && mix.alerts().stream().anyMatch(a -> "DECLINING_PAYTM_SHARE".equals(a.alertKey()));

    Map<String, Object> supportingMetrics = new LinkedHashMap<>();
    supportingMetrics.put("totalVolumeCount", totalTxns);
    supportingMetrics.put("eligibleValueInr", mix != null ? mix.eligibleValueInr() : BigDecimal.ZERO);
    supportingMetrics.put("providerValueCoveragePct", coveragePct);
    supportingMetrics.put("paytmPaymentSharePct", paytmSharePct);
    supportingMetrics.put("overallFailureRatePct", round2(overallFailPct));
    supportingMetrics.put("upiValueSharePct", round2(upiSharePct));
    supportingMetrics.put("cardValueSharePct", round2(cardSharePct));
    if (features != null) {
      supportingMetrics.put("highTicketOver2kCount", (int) highTicketCount);
      supportingMetrics.put("highTicketFailureRatePct", round2(highTicketFailPct));
    }
    if (mlPrediction != null) {
      supportingMetrics.put("mlCohortSegment", mlPrediction.merchantSegment());
      supportingMetrics.put("mlReliability", mlPrediction.reliabilityStatus().name());
    }

    // 1. Insufficient transactions or insufficient explicit provider attribution coverage
    if (mix == null
        || totalTxns < DecisionThresholds.MIN_TXNS_FOR_INFERENCE
        || paytmSharePct == null
        || coveragePct < PaymentMixAnalyticsService.MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT) {
      int score = totalTxns < DecisionThresholds.MIN_TXNS_FOR_INFERENCE
          ? clampScore((int) totalTxns * 4)
          : clampScore((int) Math.round(coveragePct));
      String reason = totalTxns < DecisionThresholds.MIN_TXNS_FOR_INFERENCE
          ? String.format(
              Locale.ROOT,
              "Only %d collection transaction(s) observed (minimum %d required for deterministic opportunity scoring).",
              totalTxns,
              DecisionThresholds.MIN_TXNS_FOR_INFERENCE)
          : String.format(
              Locale.ROOT,
              "Explicit payment-provider coverage is %.2f%% (below the 30.0%% minimum required to evaluate Paytm vs competitor share without guessing).",
              coveragePct);
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_INSUFFICIENT_PROVIDER_DATA,
          "LOW",
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          reason,
          missingData,
          "Import transaction exports with explicit paymentProvider attribution (>= 30% coverage and >= 5 transactions) before prioritizing commercial actions.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 2. Payment failure opportunity
    if (overallFailPct >= 12.0) {
      int score = clampScore(58 + (int) Math.round((overallFailPct - 12.0) * 1.6)
          + (eligibleValueInr >= 50_000.0 ? 10 : 0));
      String priority = score >= 75 ? "HIGH" : "MEDIUM";
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_PAYMENT_FAILURE_OPPORTUNITY,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          String.format(
              Locale.ROOT,
              "Observed %.2f%% payment failure rate across %d collection transaction(s), indicating checkout recovery potential.",
              overallFailPct,
              totalTxns),
          missingData,
          "Audit the highest-failing payment method/channel and configure resilient retry or fallback payment acceptance options.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 3. High-ticket (>₹2,000) acceptance opportunity
    if (highTicketCount >= 3 && (highTicketFailPct >= 15.0 || (highTicketFailPct - lowTicketFailPct) >= 10.0)) {
      int score = clampScore(56 + (int) Math.round(highTicketFailPct * 0.7)
          + Math.min(15, (int) highTicketCount * 2));
      String priority = score >= 70 ? "HIGH" : "MEDIUM";
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_HIGH_TICKET_ACCEPTANCE_OPPORTUNITY,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          String.format(
              Locale.ROOT,
              "High-ticket (>₹2,000) orders (%d observed) failed at %.2f%% compared to %.2f%% on smaller orders.",
              (int) highTicketCount,
              highTicketFailPct,
              lowTicketFailPct),
          missingData,
          "Review high-ticket (>₹2,000) acceptance friction, UPI/bank transaction caps, and card/EMI fallback availability.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 4. Low Paytm share opportunity (explicitly attributed providers only; never claims merchant will switch)
    if (paytmSharePct < 40.0) {
      int score = clampScore(52 + (int) Math.round((40.0 - paytmSharePct) * 0.85)
          + (eligibleValueInr >= 50_000.0 ? 10 : 0));
      String priority = (paytmSharePct < 20.0 && eligibleValueInr >= 25_000.0) ? "HIGH" : "MEDIUM";
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_LOW_PAYTM_SHARE_OPPORTUNITY,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          String.format(
              Locale.ROOT,
              "Paytm accounts for %.2f%% of identifiable eligible volume (₹%s eligible volume at %.2f%% provider coverage), leaving substantial volume on other identifiable providers.",
              paytmSharePct,
              mix.eligibleValueInr().toPlainString(),
              coveragePct),
          missingData,
          "Evaluate commercial pricing scenarios via the MDR Simulator and review QR/Soundbox placement or settlement SLA options with the merchant (no switch is assumed).",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 5. High card volume opportunity
    if (cardSharePct >= 30.0) {
      int score = clampScore(48 + (int) Math.round((cardSharePct - 30.0) * 0.75)
          + (eligibleValueInr >= 50_000.0 ? 10 : 0));
      String priority = cardSharePct >= 50.0 ? "HIGH" : "MEDIUM";
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_HIGH_CARD_OPPORTUNITY,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          String.format(
              Locale.ROOT,
              "Card payments represent %.2f%% of observed transaction value, creating fee-optimization sensitivity across card MDR tiers.",
              cardSharePct),
          missingData,
          "Model explicit current vs proposed card MDR economics in the MDR Scenario Simulator and review acceptance cost structure.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 6. High UPI volume
    if (upiSharePct >= 65.0 && upiValueInr >= 50_000.0) {
      int score = clampScore(46 + (int) Math.round((upiSharePct - 65.0) * 0.45)
          + Math.min(20, (int) (upiValueInr / 25_000.0)));
      String priority = upiValueInr >= 100_000.0 ? "HIGH" : "MEDIUM";
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_HIGH_UPI_VOLUME,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          String.format(
              Locale.ROOT,
              "UPI represents %.2f%% of payment value (₹%.2f), indicating high-frequency digital UPI throughput.",
              upiSharePct,
              upiValueInr),
          missingData,
          "Review settlement turnaround, Soundbox/QR reconciliation health, and eligible merchant working-capital products grounded in observed UPI turnover.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 7. High Paytm share retention
    if (paytmSharePct >= 70.0) {
      int score = clampScore(42 + (int) Math.round((paytmSharePct - 70.0) * 0.65)
          + (hasDecliningPaytmAlert ? 18 : 0));
      String priority = hasDecliningPaytmAlert ? "HIGH" : "MEDIUM";
      String reason = hasDecliningPaytmAlert
          ? String.format(
              Locale.ROOT,
              "Paytm accounts for %.2f%% of identifiable eligible value, and historical comparison detected a recent Paytm share decline.",
              paytmSharePct)
          : String.format(
              Locale.ROOT,
              "Paytm accounts for %.2f%% of identifiable eligible value, representing a high-concentration retention relationship.",
              paytmSharePct);
      return new MerchantOpportunityScore(
          merchantId,
          CLASS_HIGH_PAYTM_SHARE_RETENTION,
          priority,
          score,
          SCORING_METHODOLOGY,
          true,
          supportingMetrics,
          reason,
          missingData,
          "Prioritize account retention review, settlement SLA monitoring, and proactive pricing defense to protect existing Paytm share.",
          reliability,
          mlSegmentRef,
          CALCULATION_VERSION);
    }

    // 8. Healthy / balanced payment mix
    int healthyScore = clampScore(25 + (int) Math.round((100.0 - overallFailPct) * 0.1));
    return new MerchantOpportunityScore(
        merchantId,
        CLASS_HEALTHY_PAYMENT_MIX,
        "LOW",
        healthyScore,
        SCORING_METHODOLOGY,
        true,
        supportingMetrics,
        String.format(
            Locale.ROOT,
            "Balanced payment mix observed: %.2f%% Paytm share among identifiable providers, %.2f%% failure rate, and %.2f%% provider coverage.",
            paytmSharePct,
            overallFailPct,
            coveragePct),
        missingData,
        "Maintain current payment acceptance setup and continue periodic monitoring of failure and provider-mix trends.",
        reliability,
        mlSegmentRef,
        CALCULATION_VERSION);
  }

  private List<String> collectMissingData(
      PaymentMixReport mix,
      MerchantFeatures features,
      MlPrediction mlPrediction) {
    List<String> missing = new ArrayList<>();
    if (mix == null || mix.totalVolumeCount() < DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      long count = mix == null ? 0L : mix.totalVolumeCount();
      missing.add("At least " + DecisionThresholds.MIN_TXNS_FOR_INFERENCE
          + " collection transactions are needed (observed " + count + ").");
    }
    if (mix == null || mix.providerValueCoveragePct() < PaymentMixAnalyticsService.MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT) {
      double cov = mix == null ? 0.0 : mix.providerValueCoveragePct();
      missing.add(String.format(
          Locale.ROOT,
          "Provider attribution coverage is %.2f%% (< 30.0%% threshold); unknown provider rows cannot be attributed.",
          cov));
    }
    if (features != null && !features.settlementDataObserved()) {
      missing.add("Settlement clearing timestamps/statuses were not present in the transaction batch.");
    }
    if (mlPrediction == null) {
      missing.add("Optional Tribuo ML cohort prediction was not available or not supplied.");
    }
    return missing;
  }

  private String determineReliability(long totalTxns, double coveragePct, MlPrediction mlPrediction) {
    if (totalTxns < DecisionThresholds.MIN_TXNS_FOR_INFERENCE
        || coveragePct < PaymentMixAnalyticsService.MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT) {
      return PredictionReliability.INSUFFICIENT_DATA.name();
    }
    if (coveragePct < 60.0
        || totalTxns < DecisionThresholds.HEALTHY_MIN_TXNS
        || (mlPrediction != null && mlPrediction.reliabilityStatus() != PredictionReliability.VALID)) {
      return PredictionReliability.LOW_CONFIDENCE.name();
    }
    return PredictionReliability.VALID.name();
  }

  private double computeOverallFailurePct(PaymentMixReport mix, MerchantFeatures features) {
    if (mix != null && mix.totalVolumeCount() > 0 && mix.paymentMethods() != null) {
      long failed = mix.paymentMethods().stream().mapToLong(PaymentMethodStat::failedCount).sum();
      return failed * 100.0 / mix.totalVolumeCount();
    }
    if (features != null) {
      return (features.failedShare() + features.cancelledAbandonedShare()) * 100.0;
    }
    return 0.0;
  }

  private double methodValueSharePct(PaymentMixReport mix, String targetMethod) {
    if (mix == null || mix.paymentMethods() == null) {
      return 0.0;
    }
    return mix.paymentMethods().stream()
        .filter(m -> targetMethod.equalsIgnoreCase(m.paymentMethod()))
        .mapToDouble(PaymentMethodStat::valueSharePct)
        .sum();
  }

  private double methodValueInr(PaymentMixReport mix, String targetMethod) {
    if (mix == null || mix.paymentMethods() == null) {
      return 0.0;
    }
    return mix.paymentMethods().stream()
        .filter(m -> targetMethod.equalsIgnoreCase(m.paymentMethod()))
        .map(PaymentMethodStat::valueInr)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .doubleValue();
  }

  private static int clampScore(int value) {
    return Math.max(0, Math.min(100, value));
  }

  private static double round2(double value) {
    return Math.round(value * 100.0) / 100.0;
  }
}
