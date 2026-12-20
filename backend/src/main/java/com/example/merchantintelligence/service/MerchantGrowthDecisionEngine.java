package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.MerchantOpportunityScore;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.PredictionReliability;
import com.example.merchantintelligence.model.MdrRateCard;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MdrRateCardRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Phase 6 Central AI Decision Engine integrating Oracle Tribuo ML predictions,
 * PredictionReliability, PaymentMixAnalyticsService (method/provider/flow),
 * MerchantOpportunityScoringService, loadable MDR rate cards, and ComplianceGuardrail.
 * Refuses to fabricate AI recommendations if the Tribuo model bundle is missing or corrupt.
 */
@Service
public class MerchantGrowthDecisionEngine {

  public record ProductFitOption(
      String productCode,
      String productName,
      boolean eligible,
      boolean requiresCatalogConfirmation,
      String fitReason,
      int rankScore
  ) {
  }

  public record GrowthDecisionResult(
      String merchantId,
      String modelVersion,
      String merchantSegment,
      String mlOpportunityClass,
      double opportunityProbability,
      boolean anomalyDetected,
      double anomalyScore,
      BigDecimal projected30dVolumeInr,
      String predictionReliability,
      String selectedOpportunity,
      String recommendedAction,
      String productFit,
      String merchantBenefit,
      String paytmBenefit,
      String commercialCostsAndRisks,
      String recommendationRationale,
      List<ProductFitOption> rankedOptions,
      List<String> supportingEvidence,
      List<String> missingInformation,
      List<String> limitations,
      String suggestedNextAction,
      List<String> decisionTrace
  ) {
  }

  private final MerchantIntelligenceEngine intelligence = new MerchantIntelligenceEngine();
  private final MerchantFeatureExtractor featureExtractor;
  private final MlModelRegistry mlModelRegistry;
  private final PaymentMixAnalyticsService paymentMixService;
  private final MerchantOpportunityScoringService opportunityService;
  private final MdrRateCardRepository rateCardRepo;
  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final ConsentService consentService;

  public MerchantGrowthDecisionEngine(
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry,
      PaymentMixAnalyticsService paymentMixService,
      MerchantOpportunityScoringService opportunityService,
      MdrRateCardRepository rateCardRepo,
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      ConsentService consentService) {
    this.featureExtractor = featureExtractor;
    this.mlModelRegistry = mlModelRegistry;
    this.paymentMixService = paymentMixService;
    this.opportunityService = opportunityService;
    this.rateCardRepo = rateCardRepo;
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.consentService = consentService;
  }

  public GrowthDecisionResult evaluateActiveMerchant(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    return evaluate(ownerSub, mid, txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid));
  }

  public GrowthDecisionResult evaluate(String ownerSub, String merchantId, List<Transaction> collections) {
    if (!mlModelRegistry.isReady()) {
      throw new AiCoreUnavailableException(
          "INSUFFICIENT_MODEL: Serialized Tribuo ML bundle is unavailable (" + mlModelRegistry.getLastError() + ").");
    }

    collections = collections.stream().filter(DecisionLedger::isCollection).toList();
    MerchantFeatures features = featureExtractor.extract(collections);
    MlPrediction prediction = mlModelRegistry.predict(features);
    DecisionLedger ledger = DecisionLedger.from(collections);
    var bundle = intelligence.analyze(features, prediction, ledger);
    var plan = bundle.selected();
    PredictionReliability reliability = PredictionReliability.valueOf(bundle.dataQuality().modelReliability());
    boolean hold = reliability == PredictionReliability.INSUFFICIENT_DATA
        || reliability == PredictionReliability.UNSUPPORTED_PROFILE;
    boolean advisory = reliability == PredictionReliability.LOW_CONFIDENCE;
    boolean review = advisory || MerchantIntelligenceEngine.CAT_HIGH_TICKET.equals(plan.recommendationCategory());
    PaymentMixReport mix = paymentMixService.analyzeTransactions(merchantId, collections);
    MerchantOpportunityScore heuristicOpp = opportunityService.score(mix, features, prediction);

    double successRate = Math.max(0.0, 1.0 - features.failedShare());

    List<String> trace = new ArrayList<>();
    trace.add("1. Extracted 16 privacy-safe features across " + features.transactionCount() + " collections.");
    trace.add("2. Tribuo " + prediction.modelVersion() + " -> segment=" + prediction.merchantSegment()
        + ", classScore=" + String.format(Locale.ROOT, "%.3f", prediction.opportunityConfidence())
        + ", anomalyScore=" + String.format(Locale.ROOT, "%.3f", prediction.anomalyScore())
        + ", reliability=" + reliability.name() + ".");

    List<String> evidence = new ArrayList<>();
    String modelSummary = "Tribuo segment " + prediction.merchantSegment() + ", class " + prediction.opportunityType()
        + String.format(Locale.ROOT, ", class score %.1f%%.", prediction.opportunityConfidence() * 100.0);
    if (!hold) evidence.add(modelSummary);
    evidence.add("Trailing 30-day UPI volume ₹" + ledger.metrics().monthlyUpiVolume() + ".");
    if (hold || review) evidence.add(plan.supportingEvidence());
    if (mix.paytmPaymentSharePct() != null) {
      evidence.add("Classified Paytm share: " + mix.paytmPaymentSharePct() + "% (coverage "
          + mix.providerValueCoveragePct() + "%).");
    }

    List<String> missing = new ArrayList<>(heuristicOpp.missingData());
    List<String> limitations = new ArrayList<>();
    limitations.add("Model reliability " + reliability.name() + ".");
    limitations.addAll(bundle.dataQuality().impactSummary());
    limitations.add(MerchantIntelligenceEngine.SCORE_NOTE);
    if (mix.providerValueCoveragePct() < 50.0) {
      limitations.add("Provider attribution coverage is " + mix.providerValueCoveragePct() + "% (<50%); share conclusions withheld.");
    }

    // Check if an approved rate card exists for this owner
    List<MdrRateCard> approvedCards = ownerSub == null ? List.of()
        : rateCardRepo.findByOwnerSubOrderByCreatedAtDesc(ownerSub).stream()
            .filter(c -> MdrRateCard.STATUS_APPROVED.equals(c.getApprovalStatus()))
            .toList();
    boolean hasApprovedRateCard = !approvedCards.isEmpty();
    if (!hasApprovedRateCard) {
      missing.add("No approved MDR rate card loaded; commercial fee simulation requires explicit assumptions.");
    }

    // Review and safety decisions precede commercial ranking. Never present a live
    // product as eligible when only a simulation or a hold is supported.
    List<ProductFitOption> options = List.of();
    String productFit;
    String rationale = hold || review ? plan.whySummary()
        : modelSummary + " " + MerchantIntelligenceEngine.SCORE_NOTE + " " + heuristicOpp.scoreReason();
    String selectedOpp;
    String recommendedAction;
    String merchantBenefit;
    String paytmBenefit;
    String costsAndRisks;
    String nextAction;

    if (hold) {
      selectedOpp = reliability == PredictionReliability.INSUFFICIENT_DATA
          ? "INSUFFICIENT_DATA" : "NO_ACTION_REQUIRED";
      recommendedAction = "NO_ACTION_REQUIRED";
      productFit = "No product recommended";
      merchantBenefit = plan.benefitSummary();
      paytmBenefit = "Avoids an unsupported intervention.";
      costsAndRisks = plan.possibleTradeOffs();
      nextAction = reliability == PredictionReliability.INSUFFICIENT_DATA
          ? "Upload more transaction history." : "Request manual review of this unsupported profile.";
      trace.add("3. " + reliability + " blocked product selection.");
    } else if (review) {
      selectedOpp = plan.recommendationCategory();
      recommendedAction = plan.recommendedAction();
      productFit = advisory ? "Advisory for simulation only. No live product commitment." : "High-ticket payment review";
      merchantBenefit = plan.benefitSummary();
      paytmBenefit = "Review payment evidence before considering commercial changes.";
      costsAndRisks = plan.possibleTradeOffs();
      nextAction = plan.actionRationale();
      options = List.of(new ProductFitOption(recommendedAction, plan.actionTitle(), false, true,
          plan.actionRationale(), bundle.comparison().alternatives().get(0).priorityScore()));
      trace.add("3. " + selectedOpp + " -> " + recommendedAction + ". " + productFit);
    } else if ((MerchantIntelligenceEngine.CAT_STABLE.equals(plan.recommendationCategory())
            || (!prediction.anomalous() && prediction.opportunityConfidence() < 0.40))
        && successRate >= 0.94
        && (mix.paytmPaymentSharePct() == null || mix.paytmPaymentSharePct() >= 65.0)) {
      selectedOpp = "NO_ACTION_REQUIRED";
      recommendedAction = "NO_ACTION_REQUIRED";
      productFit = "No product change needed";
      merchantBenefit = "Acceptance (" + String.format(Locale.ROOT, "%.1f%%", successRate * 100.0)
          + ") and Paytm share are healthy; avoid unnecessary pricing changes.";
      paytmBenefit = "Preserves existing healthy margin without unnecessary MDR discounting.";
      costsAndRisks = "Zero discount erosion risk.";
      nextAction = "Continue periodic weekly reviews.";
      String reason = prediction.opportunityConfidence() < 0.40
          ? "(<0.40)"
          : "(category=" + plan.recommendationCategory() + ")";
      trace.add("3. Tribuo classScore=" + String.format(Locale.ROOT, "%.2f", prediction.opportunityConfidence())
          + " " + reason + " and healthy acceptance -> NO_ACTION_REQUIRED.");
    } else {
      options = rankProductOptions(features, prediction, mix);
      ProductFitOption topOption = options.stream().filter(ProductFitOption::eligible).findFirst().orElseThrow();
      productFit = topOption.productName()
          + (topOption.requiresCatalogConfirmation() ? " [Requires catalog confirmation]" : "");
      selectedOpp = resolveOpportunityClass(features, prediction, mix, topOption);
      recommendedAction = topOption.productCode();
      merchantBenefit = "Targets improved acceptance and checkout reliability on " + topOption.productName()
          + (hasApprovedRateCard ? " under approved rate-card assumptions." : " (simulate MDR savings with explicit assumptions).");
      paytmBenefit = "Potential payment flow opportunity (" + selectedOpp + "), Tribuo class score "
          + String.format(Locale.ROOT, "%.0f%%", prediction.opportunityConfidence() * 100.0) + ".";
      costsAndRisks = "Subject to RBI/NPCI zero-MDR rules on eligible UPI, compliance guardrails (no customer surcharges), and processing cost verification.";
      nextAction = "Review evidence, run MDR Scenario Simulator if pricing changes are considered, and explicitly Approve or Decline.";
      trace.add("3. Tribuo + mix selected " + selectedOpp + " with top product fit " + topOption.productCode()
          + " (rankScore=" + topOption.rankScore() + ").");
    }

    ComplianceGuardrail.assertNoUnsupportedCashClaim(rationale, ledger.cashEvidence());
    ComplianceGuardrail.assertNoUnsupportedCashClaim(merchantBenefit, ledger.cashEvidence());
    ComplianceGuardrail.assertNoUnsupportedCashClaim(nextAction, ledger.cashEvidence());

    return new GrowthDecisionResult(
        merchantId,
        prediction.modelVersion(),
        prediction.merchantSegment(),
        prediction.opportunityType(),
        round4(prediction.opportunityConfidence()),
        prediction.anomalous(),
        round4(prediction.anomalyScore()),
        BigDecimal.valueOf(prediction.projected30dVolumeInr()).setScale(2, RoundingMode.HALF_UP),
        reliability.name(),
        selectedOpp,
        recommendedAction,
        productFit,
        merchantBenefit,
        paytmBenefit,
        costsAndRisks,
        rationale,
        options,
        evidence,
        missing,
        limitations,
        nextAction,
        trace
    );
  }

  private List<ProductFitOption> rankProductOptions(
      MerchantFeatures f,
      MlPrediction pred,
      PaymentMixReport mix) {
    List<ProductFitOption> list = new ArrayList<>();
    int mlBoost = (int) Math.round(pred.opportunityConfidence() * 35.0);

    int qrScore = 40 + mlBoost
        + (f.upiCountShare() >= 0.60 ? 15 : 0)
        + (mix.paytmPaymentSharePct() != null && mix.paytmPaymentSharePct() < 50.0 ? 15 : 0);
    list.add(new ProductFitOption("PAYTM_DYNAMIC_QR_SOUNDBOX", "Paytm Dynamic QR & Soundbox",
        f.upiCountShare() >= 0.30, false,
        "Fits merchants with strong in-store UPI volume needing instant audio confirmation or share growth.", qrScore));

    int pgScore = 35 + mlBoost
        + (pred.anomalous() || f.highTicketFailedCount() >= 2 ? 22 : 0)
        + (f.highTicketOver2kShare() >= 0.25 ? 12 : 0);
    list.add(new ProductFitOption("PAYTM_PG_SUPER_ROUTER", "Paytm Payment Gateway / Fallback Routing",
        f.transactionCount() >= 5, true,
        "Fits merchants with high-ticket failures or checkout drop-offs requiring resilient routing.", pgScore));

    int posScore = 30 + mlBoost + (f.upiCountShare() < 0.70 ? 18 : 0);
    list.add(new ProductFitOption("PAYTM_ALL_IN_ONE_POS", "Paytm All-in-One POS / Card Acceptance",
        f.upiCountShare() < 0.85, false,
        "Fits merchants with meaningful card / high-ticket counter volume.", posScore));

    int linkScore = 25 + mlBoost + (f.pendingSettlementInr() > 0.0 ? 15 : 0);
    list.add(new ProductFitOption("PAYTM_PAYMENT_LINKS_RECON", "Paytm Payment Links & Settlement Reconciliation",
        true, true,
        "Fits merchants needing remote collections or tighter settlement tracking.", linkScore));

    list.sort(Comparator.comparingInt(ProductFitOption::rankScore).reversed());
    return list;
  }

  private String resolveOpportunityClass(
      MerchantFeatures f,
      MlPrediction pred,
      PaymentMixReport mix,
      ProductFitOption topOption) {
    double successRate = Math.max(0.0, 1.0 - f.failedShare());
    if (pred.anomalous() || f.highTicketFailedCount() >= 2 || successRate < 0.90) {
      return "PAYMENT_ACCEPTANCE_IMPROVEMENT";
    }
    if (mix.paytmPaymentSharePct() != null && mix.paytmPaymentSharePct() < 45.0) {
      return "PAYMENT_SHARE_GROWTH";
    }
    if (f.highTicketOver2kShare() >= 0.30 || pred.opportunityConfidence() >= 0.70) {
      return "HIGH_VALUE_MERCHANT_RETENTION";
    }
    return switch (topOption.productCode()) {
      case "PAYTM_ALL_IN_ONE_POS" -> "CARD_ACCEPTANCE_OPPORTUNITY";
      case "PAYTM_PAYMENT_LINKS_RECON" -> "SETTLEMENT_RELATED_OPPORTUNITY";
      default -> "QR_POS_GATEWAY_PRODUCT_FIT";
    };
  }

  private double round4(double v) {
    return Math.round(v * 10000.0) / 10000.0;
  }
}
