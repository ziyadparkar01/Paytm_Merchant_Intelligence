package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityIssue;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationAlternative;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.StructuredEvidence;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.PredictionReliability;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Pure, deterministic Phase 2 intelligence & decision engine built on top of the Tribuo ML ensemble.
 * Assesses ledger data quality, computes self-historical comparisons, synthesizes 6-part structured
 * evidence, enforces product suitability/eligibility gates across 6 outcomes, and generates ranked
 * multi-option comparisons without external LLM calls or fabricated benchmarks.
 */
@Component
public class MerchantIntelligenceEngine {

  public static final String QUALITY_GOOD = "GOOD";
  public static final String QUALITY_NEEDS_ATTENTION = "NEEDS_ATTENTION";
  public static final String QUALITY_INSUFFICIENT = "INSUFFICIENT";

  public static final String CAT_HIGH_TICKET = "HIGH_TICKET_RETENTION";
  public static final String CAT_SETTLEMENT = "SETTLEMENT_RECONCILIATION_OPT";
  public static final String CAT_UPI_GROWTH = "UPI_GROWTH_ENGAGEMENT";
  public static final String CAT_STABLE = "STABLE_HEALTHY_ACCEPTANCE";
  public static final String CAT_NO_ACTION = "NO_ACTION";
  public static final String CAT_INSUFFICIENT = "INSUFFICIENT_DATA";

  static final String ADVISORY =
      "Low confidence advisory for simulation only. No live product commitment.";
  static final String SCORE_NOTE =
      "The temperature-scaled class score ranks model categories. Reliability also depends on data quality and training coverage. "
          + "It does not estimate the probability of recovery or product success.";

  private static final String PEAK_MONTH_DISCLOSURE =
      "Eligibility uses a past peak month, not the latest 30 days.";

  public record SelectedRecommendation(
      String recommendationCategory,
      String recommendedAction,
      String actionTitle,
      String actionRationale,
      String supportingEvidence,
      String benefitSummary,
      String eligibilityRequirements,
      String possibleTradeOffs,
      String riskLevel,
      String whySummary,
      BigDecimal projectedRetainedMonthlyInr
  ) {
    /** Pre-Phase-2 compatibility constructor (supportingEvidence was previously folded into actionRationale). */
    public SelectedRecommendation(
        String recommendationCategory,
        String recommendedAction,
        String actionTitle,
        String actionRationale,
        String benefitSummary,
        String eligibilityRequirements,
        String possibleTradeOffs,
        String riskLevel,
        String whySummary,
        BigDecimal projectedRetainedMonthlyInr) {
      this(recommendationCategory, recommendedAction, actionTitle, actionRationale, actionRationale,
          benefitSummary, eligibilityRequirements, possibleTradeOffs, riskLevel, whySummary,
          projectedRetainedMonthlyInr);
    }
  }

  public record IntelligenceBundle(
      DataQualityReport dataQuality,
      HistoricalSelfComparison historicalComparison,
      StructuredEvidence structuredEvidence,
      RecommendationComparison comparison,
      SelectedRecommendation selected
  ) {
  }

  public DataQualityReport assessDataQuality(
      MerchantFeatures f,
      MlPrediction p,
      boolean cashEvidencePresent) {
    List<DataQualityIssue> issues = new ArrayList<>();
    boolean insufficient = false;
    boolean needsAttention = false;

    if (f == null
        || f.transactionCount() < DecisionThresholds.MIN_TXNS_FOR_INFERENCE
        || f.observedDays() < DecisionThresholds.MIN_DAYS_FOR_INFERENCE
        || f.totalVolumeInr() <= 0.0) {
      insufficient = true;
      long count = f == null ? 0 : f.transactionCount();
      issues.add(new DataQualityIssue(
          "INSUFFICIENT_VOLUME",
          "HIGH",
          "Insufficient transaction volume or span",
          count,
          String.format(Locale.ROOT,
              "Requires at least %d valid transactions across %d+ days with >₹0 successful volume before product recommendations.",
              DecisionThresholds.MIN_TXNS_FOR_INFERENCE, DecisionThresholds.MIN_DAYS_FOR_INFERENCE)
      ));
    } else if (f.transactionCount() < DecisionThresholds.HEALTHY_MIN_TXNS
        || f.observedDays() < DecisionThresholds.HEALTHY_MIN_DAYS) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "INCOMPLETE_HISTORY",
          "MEDIUM",
          "Short or incomplete transaction history (" + f.transactionCount() + " txns over " + f.observedDays() + " days)",
          f.transactionCount(),
          "Short windows increase trend variance and lower eligibility for credit or working-capital products."
      ));
    }

    if (f != null && f.missingTimestampCount() > 0) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "MISSING_TIMESTAMPS",
          f.missingTimestampCount() > f.transactionCount() * 0.30 ? "HIGH" : "MEDIUM",
          "Missing transaction timestamps",
          f.missingTimestampCount(),
          "Fallback timestamps distort daily growth velocity and period-over-period comparisons."
      ));
    }

    if (f != null && f.duplicateTransactionCount() > 0) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "DUPLICATE_TRANSACTIONS",
          "MEDIUM",
          "Potential duplicate transaction records",
          f.duplicateTransactionCount(),
          "Repeated amount/channel/timestamp records can inflate volume and skew failure ratios."
      ));
    }

    if (f != null && f.invalidAmountCount() > 0) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "INVALID_AMOUNTS",
          "MEDIUM",
          "Malformed or non-positive transaction amounts excluded",
          f.invalidAmountCount(),
          "Corrupted rows were excluded before feature extraction, reducing completeness."
      ));
    }

    if (f != null && (f.missingSettledAtCount() > 0 || !f.settlementDataObserved())) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "MISSING_SETTLEMENT_INFO",
          f.settlementDataObserved() ? "LOW" : "MEDIUM",
          "Incomplete or missing settlement timestamps (settledAt)",
          Math.max(f.missingSettledAtCount(), f.settlementDataObserved() ? 0 : 1),
          "Settlement lag relies on conservative defaults when payout timestamps are omitted."
      ));
    }

    if (!insufficient && p != null && (p.outOfDistribution()
        || p.reliabilityStatus() == PredictionReliability.UNSUPPORTED_PROFILE)) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "UNSUPPORTED_PROFILE",
          "HIGH",
          "Out-of-distribution merchant profile",
          1,
          String.format(Locale.ROOT,
              "Feature deviation (max |z|=%.2f, cluster distance=%.2f) sits outside validated training support.",
              p.maxOutlierZScore(), p.clusterDistance())
      ));
    } else if (p != null && p.maxOutlierZScore() > 3.5) {
      needsAttention = true;
      issues.add(new DataQualityIssue(
          "UNUSUAL_DISTRIBUTION",
          "MEDIUM",
          "Unusual feature distribution detected",
          1,
          String.format(Locale.ROOT,
              "One or more operational metrics deviate sharply (max |z|=%.2f); treat forecasts cautiously.",
              p.maxOutlierZScore())
      ));
    }

    String qualityStatus = insufficient
        ? QUALITY_INSUFFICIENT
        : (needsAttention ? QUALITY_NEEDS_ATTENTION : QUALITY_GOOD);
    PredictionReliability reliability = p == null ? PredictionReliability.VALID : p.reliabilityStatus();
    if (insufficient || reliability == PredictionReliability.INSUFFICIENT_DATA) {
      reliability = PredictionReliability.INSUFFICIENT_DATA;
    } else if (p != null && p.outOfDistribution()) {
      reliability = PredictionReliability.UNSUPPORTED_PROFILE;
    }

    List<String> impactSummary = new ArrayList<>();
    if (reliability == PredictionReliability.INSUFFICIENT_DATA) {
      impactSummary.add("Recommendation Engine blocked financial product advice (INSUFFICIENT_DATA) until more clean history is uploaded.");
    } else if (reliability == PredictionReliability.UNSUPPORTED_PROFILE) {
      impactSummary.add("Profile lies outside training distribution; automated product actions were withheld (NO_ACTION).");
    } else if (reliability == PredictionReliability.LOW_CONFIDENCE) {
      impactSummary.add(ADVISORY);
      if (p.reliabilityReasons() != null) {
        for (String reason : p.reliabilityReasons()) {
          impactSummary.add(reason.replace("calibrated prob=", "class score="));
        }
      }
    } else if (QUALITY_NEEDS_ATTENTION.equals(qualityStatus)) {
      impactSummary.add("Review data gaps before considering product changes.");
    } else {
      impactSummary.add("Transaction timestamps, settlement records, and feature distributions are complete and within validated support.");
    }

    return new DataQualityReport(qualityStatus, reliability.name(), cashEvidencePresent, issues, impactSummary);
  }

  public HistoricalSelfComparison computeHistoricalComparison(MerchantFeatures f) {
    if (f == null || f.priorWindowTxCount() < 2 || f.recentWindowTxCount() < 2) {
      return new HistoricalSelfComparison(
          false,
          "Insufficient span for prior-vs-recent window split",
          f != null ? f.priorWindowTxCount() : 0,
          f != null ? f.recentWindowTxCount() : 0,
          0.0,
          0.0,
          0.0,
          0.0,
          0.0,
          0.0,
          round1(f != null ? f.highTicketFailureRate() * 100.0 : 0.0),
          round1(f != null ? f.lowTicketFailureRate() * 100.0 : 0.0),
          "At least 2+ days and 4+ transactions are required to compare this merchant against its own prior period. No external industry benchmarks are fabricated."
      );
    }

    double priorPct = round1(f.priorSuccessRate() * 100.0);
    double recentPct = round1(f.recentSuccessRate() * 100.0);
    double rateDeltaPp = round1(recentPct - priorPct);
    double volPct = round1(f.recentGrowthRate() * 100.0);

    return new HistoricalSelfComparison(
        true,
        "Second half vs first half of uploaded window (" + f.observedDays() + " days)",
        f.priorWindowTxCount(),
        f.recentWindowTxCount(),
        volPct,
        priorPct,
        recentPct,
        rateDeltaPp,
        Math.round(f.priorAvgTicketInr()),
        Math.round(f.recentAvgTicketInr()),
        round1(f.highTicketFailureRate() * 100.0),
        round1(f.lowTicketFailureRate() * 100.0),
        "All comparisons are measured strictly against this merchant's own earlier period; no external industry benchmarks are assumed."
    );
  }

  /**
   * The caller supplies {@code max(trailing-30d UPI, past-peak-month UPI)} without a provenance
   * flag. When that figure materially exceeds the ledger-wide trailing UPI run-rate derivable
   * from the features, it can only have been sourced from a past peak month; in that case the
   * engine discloses the basis rather than implying it is the latest 30 days.
   */
  private static boolean usesPeakMonthFallback(MerchantFeatures f, BigDecimal monthlyUpiVolume) {
    if (f == null || monthlyUpiVolume == null || f.observedDays() <= 0) {
      return false;
    }
    double trailingUpiRunRate = f.observedDays() >= 7
        ? f.upiVolumeInr() * (30.0 / f.observedDays())
        : f.upiVolumeInr();
    return trailingUpiRunRate > 0.0
        && monthlyUpiVolume.doubleValue() > trailingUpiRunRate * 1.05;
  }

  public IntelligenceBundle analyze(
      MerchantFeatures f,
      MlPrediction p,
      boolean eligibleAbove1L,
      BigDecimal monthlyUpiVolume,
      long largeUpiCount,
      BigDecimal largeUpiVolume,
      long atRiskCount,
      BigDecimal atRiskVolume,
      BigDecimal projectedMdrCost,
      boolean cashEvidencePresent) {

    return analyze(f, p, eligibleAbove1L, monthlyUpiVolume, largeUpiCount, atRiskVolume,
        projectedMdrCost, cashEvidencePresent, new DecisionLedger.Failures(atRiskCount, 0, 0, 0),
        usesPeakMonthFallback(f, monthlyUpiVolume));
  }

  IntelligenceBundle analyze(MerchantFeatures f, MlPrediction p, DecisionLedger input) {
    var ledger = input.metrics();
    return analyze(f, p, ledger.eligibleAbove1L(), ledger.monthlyUpiVolume(), ledger.largeUpiCount(),
        ledger.atRiskVolume(), ledger.projectedMdrCost(), input.cashEvidence(), input.failures(), false);
  }

  private IntelligenceBundle analyze(
      MerchantFeatures f, MlPrediction p, boolean eligibleAbove1L, BigDecimal monthlyUpiVolume,
      long largeUpiCount, BigDecimal atRiskVolume, BigDecimal projectedMdrCost,
      boolean cashEvidencePresent, DecisionLedger.Failures failures, boolean peakMonthFallback) {
    DataQualityReport dataQuality = assessDataQuality(f, p, cashEvidencePresent);
    HistoricalSelfComparison history = computeHistoricalComparison(f);

    List<RecommendationAlternative> alternatives = evaluateCandidates(
        f, p, dataQuality, eligibleAbove1L, monthlyUpiVolume, largeUpiCount, failures,
        atRiskVolume, peakMonthFallback);

    RecommendationAlternative winner = alternatives.stream()
        .filter(RecommendationAlternative::recommended)
        .findFirst()
        .orElse(alternatives.get(0));

    String preferredRationale = buildPreferredRationale(winner, alternatives, p, dataQuality);

    String riskLevel = determineRiskLevel(winner, f, p, eligibleAbove1L, dataQuality);
    BigDecimal retainedInr = scenarioAmount(winner.recommendationCategory(), f, atRiskVolume);

    boolean advisory = PredictionReliability.LOW_CONFIDENCE.name().equals(dataQuality.modelReliability());
    boolean highTicket = CAT_HIGH_TICKET.equals(winner.recommendationCategory());
    String advice = highTicket ? " " + failures.advice() : "";
    String rationale = (advisory ? ADVISORY + " " : "") + winner.supportingEvidence()
        + advice;
    String whySummary = "Data quality " + dataQuality.dataQualityStatus() + " | Model reliability "
        + dataQuality.modelReliability() + " | Segment " + p.merchantSegment() + ". "
        + preferredRationale + (highTicket ? " " + failures.evidence() + advice : "");

    SelectedRecommendation selected = new SelectedRecommendation(
        winner.recommendationCategory(),
        winner.actionCode(),
        winner.title(),
        rationale,
        winner.supportingEvidence(),
        winner.expectedBenefit(),
        winner.eligibilityRequirements(),
        winner.possibleTradeOffs(),
        riskLevel,
        whySummary,
        retainedInr
    );

    StructuredEvidence evidence = buildStructuredEvidence(
        f, p, dataQuality, history, winner, preferredRationale,
        eligibleAbove1L, monthlyUpiVolume, projectedMdrCost, cashEvidencePresent, peakMonthFallback, failures);

    return new IntelligenceBundle(
        dataQuality,
        history,
        evidence,
        new RecommendationComparison(winner.recommendationCategory(), preferredRationale, alternatives),
        selected
    );
  }

  private List<RecommendationAlternative> evaluateCandidates(
      MerchantFeatures f,
      MlPrediction p,
      DataQualityReport dq,
      boolean eligibleAbove1L,
      BigDecimal monthlyUpiVolume,
      long largeUpiCount,
      DecisionLedger.Failures failures,
      BigDecimal atRiskVolume,
      boolean peakMonthFallback) {

    String eligibilityDisclosure = peakMonthFallback ? " " + PEAK_MONTH_DISCLOSURE : "";
    boolean blockedByInsufficient = PredictionReliability.INSUFFICIENT_DATA.name().equals(dq.modelReliability());
    boolean blockedByOod = PredictionReliability.UNSUPPORTED_PROFILE.name().equals(dq.modelReliability());
    boolean advisory = PredictionReliability.LOW_CONFIDENCE.name().equals(dq.modelReliability());
    String prefix = advisory ? "Low confidence advisory (simulation only) — " : "";
    String confLabel = blockedByInsufficient || blockedByOod ? dq.modelReliability()
        : advisory || QUALITY_NEEDS_ATTENTION.equals(dq.dataQualityStatus()) ? "LOW_CONFIDENCE" : "HIGH";

    List<RecommendationAlternative> list = new ArrayList<>();

    // 1. High-ticket review. Only recorded limit failures support an EMI eligibility check.
    boolean htVolumeOrFriction = largeUpiCount > 0 || f.highTicketOver2kCount() >= 1.0;
    boolean htTrigger = eligibleAbove1L || f.highTicketFailedCount() > 0 || f.highTicketFailureRate() >= 0.05;
    boolean htEligible = !blockedByInsufficient && !blockedByOod && htVolumeOrFriction && htTrigger;
    String htEligibilityText = htEligible
        ? String.format(Locale.ROOT,
            "Review based on %d all-method >₹2,000 attempts (%.1f%% failure rate, monthly UPI ₹%.0f). Product eligibility is unverified.",
            Math.round(f.highTicketOver2kCount()), f.highTicketFailureRate() * 100.0, monthlyUpiVolume.doubleValue())
        : (blockedByInsufficient || blockedByOod
            ? String.format(Locale.ROOT,
                "Ineligible: requires in-distribution history (>=%d txns across >=%d days).",
                DecisionThresholds.MIN_TXNS_FOR_INFERENCE, DecisionThresholds.MIN_DAYS_FOR_INFERENCE)
            : "Not triggered: negligible >₹2,000 volume and low high-ticket failure drag.");
    int htScore = !htEligible ? 5
        : ("HIGH_TICKET_RETENTION".equals(p.opportunityType()) ? 95 : 55) + (f.highTicketFailedCount() > 0 ? 10 : 0);

    // 2. SETTLEMENT_RECONCILIATION_OPT (INSTANT_SETTLEMENT)
    boolean setSignal = f.pendingSettlementInr() >= DecisionThresholds.SETTLEMENT_PENDING_MIN_INR
        || f.avgSettlementDelayHours() >= DecisionThresholds.SETTLEMENT_DELAY_MIN_HOURS;
    boolean setDataReady = f.settlementDataObserved() || f.pendingSettlementCount() > 0;
    boolean setEligible = !blockedByInsufficient && !blockedByOod && setSignal && setDataReady;
    String setEligibilityText = setEligible
        ? String.format(Locale.ROOT,
            "Eligible: ₹%.0f pending settlement across %.0f order(s) with %.1fh avg settlement time.",
            f.pendingSettlementInr(), f.pendingSettlementCount(), f.avgSettlementDelayHours())
        : (!setDataReady && !blockedByInsufficient && !blockedByOod
            ? "Ineligible: uploaded statement omitted settlement timestamps (settledAt) and has no pending settlement flags."
            : (blockedByInsufficient || blockedByOod
                ? "Ineligible: insufficient or out-of-distribution transaction history."
                : "Not triggered: settlement cycle is healthy (<"
                    + (int) DecisionThresholds.SETTLEMENT_DELAY_MIN_HOURS
                    + "h delay and minimal pending payout)."));
    int setScore = !setEligible ? 5
        : ("SETTLEMENT_RECONCILIATION_OPT".equals(p.opportunityType()) ? 95 : 50)
            + (f.pendingSettlementInr() > 15000 ? 10 : 0);

    // 3. UPI_GROWTH_ENGAGEMENT (WORKING_CAPITAL_CREDIT) — strict credit suitability check
    boolean creditHistoryOk = f.observedDays() >= DecisionThresholds.CREDIT_MIN_DAYS
        && f.transactionCount() >= DecisionThresholds.CREDIT_MIN_TXNS;
    boolean creditRiskOk = f.failedShare() < DecisionThresholds.CREDIT_MAX_FAIL_SHARE
        && f.monthlyDigitalVolumeInr() >= DecisionThresholds.CREDIT_MIN_MONTHLY_INR;
    boolean mixShiftNeed = f.cardOtherShare() >= 0.20;
    boolean creditEligible = !blockedByInsufficient && !blockedByOod && creditHistoryOk && creditRiskOk && mixShiftNeed;
    String creditEligibilityText;
    if (blockedByInsufficient || blockedByOod) {
      creditEligibilityText = String.format(Locale.ROOT,
          "Ineligible: credit suitability requires at least %d days & %d in-distribution transactions.",
          DecisionThresholds.CREDIT_MIN_DAYS, DecisionThresholds.CREDIT_MIN_TXNS);
    } else if (!creditHistoryOk || !creditRiskOk) {
      creditEligibilityText = String.format(Locale.ROOT,
          "Ineligible (Suitability Gate): requires >=%d observed days (got %d), >=%d txns (got %d), <%.0f%% failure (got %.1f%%), and >=₹%.0fk/mo volume.",
          DecisionThresholds.CREDIT_MIN_DAYS, f.observedDays(),
          DecisionThresholds.CREDIT_MIN_TXNS, f.transactionCount(),
          DecisionThresholds.CREDIT_MAX_FAIL_SHARE * 100.0, f.failedShare() * 100.0,
          DecisionThresholds.CREDIT_MIN_MONTHLY_INR / 1000.0);
    } else if (!mixShiftNeed) {
      creditEligibilityText = String.format(Locale.ROOT,
          "Not triggered: UPI already handles %.1f%% of transactions cleanly; working-capital credit adds unnecessary fee risk.",
          f.upiCountShare() * 100.0);
    } else {
      creditEligibilityText = String.format(Locale.ROOT,
          "Eligible: %.1f%% non-UPI checkout share with >=%dd steady digital volume (₹%.0f/mo) passes suitability checks.",
          f.cardOtherShare() * 100.0, DecisionThresholds.CREDIT_MIN_DAYS, f.monthlyDigitalVolumeInr());
    }
    int creditScore = !creditEligible ? 5
        : ("UPI_GROWTH_ENGAGEMENT".equals(p.opportunityType()) ? 90 : 45);

    // 4. STABLE_HEALTHY_ACCEPTANCE
    boolean stablePreferred = !blockedByInsufficient && !blockedByOod
        && "STABLE_HEALTHY_ACCEPTANCE".equals(p.opportunityType())
        && f.failedShare() < DecisionThresholds.STABLE_MAX_FAIL_SHARE
        && f.highTicketFailureRate() < DecisionThresholds.STABLE_MAX_HT_FAIL_SHARE
        && f.pendingSettlementInr() < 15000.0;
    int stableScore = stablePreferred ? 92 : (!blockedByInsufficient && !blockedByOod ? 40 : 10);

    // 5. NO_ACTION
    int noActionScore = blockedByOod ? 100 : (!htEligible && !setEligible && !creditEligible && !stablePreferred && !blockedByInsufficient ? 85 : 30);

    // 6. INSUFFICIENT_DATA
    int insufficientScore = blockedByInsufficient ? 100 : 0;

    // Pick highest priority winner deterministically
    String bestCat;
    if (blockedByInsufficient) {
      bestCat = CAT_INSUFFICIENT;
    } else if (blockedByOod) {
      bestCat = CAT_NO_ACTION;
    } else {
      // Choose highest scored eligible option
      bestCat = CAT_STABLE;
      int maxS = stableScore;
      if (htEligible && htScore > maxS) {
        maxS = htScore;
        bestCat = CAT_HIGH_TICKET;
      }
      if (setEligible && setScore > maxS) {
        maxS = setScore;
        bestCat = CAT_SETTLEMENT;
      }
      if (creditEligible && creditScore > maxS) {
        maxS = creditScore;
        bestCat = CAT_UPI_GROWTH;
      }
      if (!htEligible && !setEligible && !creditEligible && noActionScore > maxS) {
        bestCat = CAT_NO_ACTION;
      }
    }

    boolean limitReview = failures.limits() > 0 && failures.timeouts() == 0;
    list.add(new RecommendationAlternative(
        CAT_HIGH_TICKET,
        limitReview ? "UPI_EMI" : "HIGH_TICKET_REVIEW",
        prefix + failures.title(),
        htEligible,
        htEligibilityText + eligibilityDisclosure,
        failures.evidence() + String.format(Locale.ROOT,
            " Across the full all-method ledger, %.1f%% of attempts above ₹2,000 failed vs %.1f%% on smaller orders.",
            f.highTicketFailureRate() * 100.0, f.lowTicketFailureRate() * 100.0),
        htEligible ? scenarioBenefit(CAT_HIGH_TICKET, f, atRiskVolume)
            : "Not recommended for current ledger metrics.",
        failures.limits() > 0
            ? "For limit failures only, EMI or card options require issuer approval and may carry fees."
            : "Resolving payment status may require provider support.",
        "Review payment records with the provider",
        "Retrying before confirmation risks a duplicate debit.",
        confLabel,
        htScore,
        CAT_HIGH_TICKET.equals(bestCat)
    ));

    list.add(new RecommendationAlternative(
        CAT_SETTLEMENT,
        "INSTANT_SETTLEMENT",
        prefix + "Review settlement timing and reconciliation",
        setEligible,
        setEligibilityText + eligibilityDisclosure,
        String.format(Locale.ROOT,
            "Observed avg settlement delay %.1fh with ₹%.0f pending payout.",
            f.avgSettlementDelayHours(), f.pendingSettlementInr()),
        setEligible
            ? scenarioBenefit(CAT_SETTLEMENT, f, atRiskVolume)
            : "Minimal liquidity unlock given current fast settlement.",
        "Instant payout rails typically charge a nominal per-payout fee; trade-off against free T+1 bank settlement.",
        "Low — automated payout schedule & batch matching",
        "Fee erosion if margins on low-ticket items are tight.",
        confLabel,
        setScore,
        CAT_SETTLEMENT.equals(bestCat)
    ));

    list.add(new RecommendationAlternative(
        CAT_UPI_GROWTH,
        "WORKING_CAPITAL_CREDIT",
        prefix + "Review UPI acceptance and working-capital eligibility",
        creditEligible,
        creditEligibilityText + eligibilityDisclosure,
        String.format(Locale.ROOT,
            "Non-UPI rails comprise %.1f%% of orders (₹%.0f non-UPI volume) across %d observed days.",
            f.cardOtherShare() * 100.0, f.nonUpiVolumeInr(), f.observedDays()),
        creditEligible
            ? scenarioBenefit(CAT_UPI_GROWTH, f, atRiskVolume)
            : String.format(Locale.ROOT,
                "Withheld until merchant passes %d-day tenure, failure, and volume suitability gates.",
                DecisionThresholds.CREDIT_MIN_DAYS),
        "Credit lines carry financing cost/repayment obligations and require separate underwriting approval.",
        "Moderate — QR placement + underwriting KYC",
        "Taking credit with elevated failure rates could strain repayment cashflows.",
        confLabel,
        creditScore,
        CAT_UPI_GROWTH.equals(bestCat)
    ));

    list.add(new RecommendationAlternative(
        CAT_STABLE,
        "STABLE_HEALTHY_ACCEPTANCE",
        prefix + "Maintain Current Zero-MDR UPI Acceptance (Monitor Only)",
        !blockedByInsufficient && !blockedByOod,
        (blockedByInsufficient || blockedByOod
            ? "Requires valid in-distribution baseline."
            : "Always available as low-risk monitoring baseline.") + eligibilityDisclosure,
        String.format(Locale.ROOT,
            "Repeat frequency %.1f%%, overall failure %.1f%%, UPI share %.1f%%.",
            f.repeatCustomerFrequency() * 100.0, f.failedShare() * 100.0, f.upiCountShare() * 100.0),
        "₹0 added fee cost; avoids unnecessary checkout friction.",
        "Does not proactively fix high-ticket failures or settlement delays if present.",
        "Zero operational change",
        "Missed incremental recovery only if acute high-ticket or settlement bottlenecks exist.",
        confLabel,
        stableScore,
        CAT_STABLE.equals(bestCat)
    ));

    list.add(new RecommendationAlternative(
        CAT_NO_ACTION,
        "NO_ACTION",
        blockedByOod
            ? "No Action — Profile Outside Training Distribution (Safety Hold)"
            : prefix + "No Action — No Intervention Triggered",
        !blockedByInsufficient,
        (blockedByOod
            ? "Out-of-distribution profile triggered automatic safety hold."
            : "Valid fallback whenever no paid product passes cost/benefit or suitability checks.") + eligibilityDisclosure,
        blockedByOod
            ? String.format(Locale.ROOT, "Max |z|=%.2f / cluster distance=%.2f exceeds support.", p.maxOutlierZScore(), p.clusterDistance())
            : "Current failure, mix, and settlement indicators do not justify product changes.",
        "Protects merchant from unsuitable credit, fees, or uncalibrated interventions (₹0 claimed).",
        "Leaves workspace in manual observation until new ledger batches change risk signals.",
        "Zero change",
        "None",
        dq.modelReliability(),
        noActionScore,
        CAT_NO_ACTION.equals(bestCat)
    ));

    list.add(new RecommendationAlternative(
        CAT_INSUFFICIENT,
        "INSUFFICIENT_DATA",
        "Insufficient Data — Collect More Transactions Before Action",
        blockedByInsufficient,
        String.format(Locale.ROOT,
            "Active whenever ledger has <%d valid transactions, <%d days span, or ₹0 successful volume.",
            DecisionThresholds.MIN_TXNS_FOR_INFERENCE, DecisionThresholds.MIN_DAYS_FOR_INFERENCE)
            + eligibilityDisclosure,
        String.format(Locale.ROOT, "Observed %d valid txns across %d day(s).", f.transactionCount(), f.observedDays()),
        "Prevents misleading product decisions on sparse or incomplete uploads (₹0 claimed).",
        String.format(Locale.ROOT,
            "Delays automated product suggestions until complete %d+ day history is uploaded.",
            DecisionThresholds.CREDIT_MIN_DAYS),
        "Upload full CSV/PDF export",
        "None",
        "INSUFFICIENT_DATA",
        insufficientScore,
        CAT_INSUFFICIENT.equals(bestCat)
    ));

    list.sort(Comparator.comparing(RecommendationAlternative::recommended).reversed()
        .thenComparing(Comparator.comparingInt(RecommendationAlternative::priorityScore).reversed()));
    return list;
  }

  private StructuredEvidence buildStructuredEvidence(
      MerchantFeatures f,
      MlPrediction p,
      DataQualityReport dq,
      HistoricalSelfComparison hist,
      RecommendationAlternative winner,
      String preferredRationale,
      boolean eligibleAbove1L,
      BigDecimal monthlyUpiVolume,
      BigDecimal projectedMdrCost,
      boolean cashEvidencePresent,
      boolean peakMonthFallback,
      DecisionLedger.Failures failures) {

    List<String> observed = new ArrayList<>();
    observed.add(String.format(Locale.ROOT,
        "Observed %d valid merchant receipt transaction(s) over %d day(s), totaling ₹%.0f successful volume (estimated 30d run-rate ₹%.0f).",
        f.transactionCount(), f.observedDays(), f.totalVolumeInr(), f.monthlyDigitalVolumeInr()));
    observed.add(String.format(Locale.ROOT,
        "UPI represents %.1f%% of transactions (%.1f%% of value, ₹%.0f); non-UPI rails account for %.1f%% (₹%.0f).",
        f.upiCountShare() * 100.0, f.upiValueShare() * 100.0, f.upiVolumeInr(),
        f.cardOtherShare() * 100.0, f.nonUpiVolumeInr()));
    observed.add(String.format(Locale.ROOT,
        "Orders >₹2,000: %d attempt(s) (%.1f%% of ledger), with %d failure(s) (%.1f%% fail rate vs %.1f%% on orders <=₹2,000).",
        Math.round(f.highTicketOver2kCount()), f.highTicketOver2kShare() * 100.0,
        f.highTicketFailedCount(), f.highTicketFailureRate() * 100.0, f.lowTicketFailureRate() * 100.0));
    observed.add(String.format(Locale.ROOT,
        "Overall gateway fail rate is %.1f%%, customer cancel/abandon rate is %.1f%%, pending settlement is ₹%.0f (%.1fh avg settlement), and repeat customer rate is %.1f%%.",
        f.failedShare() * 100.0, f.cancelledAbandonedShare() * 100.0,
        f.pendingSettlementInr(), f.avgSettlementDelayHours(), f.repeatCustomerFrequency() * 100.0));
    if (failures.count() > 0) observed.add(failures.evidence());
    if (eligibleAbove1L) {
      observed.add(String.format(Locale.ROOT,
          "Estimated monthly UPI volume ₹%.0f exceeds ₹1,00,000; modeled 0.30%% MDR policy scenario on >₹2,000 UPI volume is ₹%.2f/mo.",
          monthlyUpiVolume.doubleValue(), projectedMdrCost.doubleValue()));
    } else {
      observed.add(String.format(Locale.ROOT,
          "Estimated monthly UPI volume ₹%.0f is below ₹1,00,000 (modeled >₹2,000 MDR exposure is ₹0.00).",
          monthlyUpiVolume.doubleValue()));
    }
    if (peakMonthFallback) {
      observed.add(String.format(Locale.ROOT,
          "%s Estimated monthly UPI volume ₹%.0f came from a past peak month in the uploaded ledger, not the trailing 30 days.",
          PEAK_MONTH_DISCLOSURE, monthlyUpiVolume.doubleValue()));
    }

    List<String> patterns = new ArrayList<>();
    if (f.highTicketOver2kCount() > 0 && f.highTicketFailureRate() > f.lowTicketFailureRate() + 0.03) {
      patterns.add(String.format(Locale.ROOT,
          "High-ticket (>₹2,000) failure rate (%.1f%%) is %.1f percentage points higher than smaller transactions (%.1f%%).",
          f.highTicketFailureRate() * 100.0,
          (f.highTicketFailureRate() - f.lowTicketFailureRate()) * 100.0,
          f.lowTicketFailureRate() * 100.0));
    }
    if (f.pendingSettlementInr() >= DecisionThresholds.SETTLEMENT_PENDING_MIN_INR
        || f.avgSettlementDelayHours() >= DecisionThresholds.SETTLEMENT_DELAY_MIN_HOURS) {
      patterns.add(String.format(Locale.ROOT,
          "Settlement backlog pattern: ₹%.0f remains pending across %.0f order(s) with %.1fh average clearing time.",
          f.pendingSettlementInr(), f.pendingSettlementCount(), f.avgSettlementDelayHours()));
    }
    if (f.cardOtherShare() >= 0.30) {
      patterns.add(String.format(Locale.ROOT,
          "Payment-mix concentration: non-UPI methods represent %.1f%% of checkouts, elevating blended acceptance cost.",
          f.cardOtherShare() * 100.0));
    }
    if (hist.baselineAvailable()) {
      patterns.add(String.format(Locale.ROOT,
          "Self-historical trend (%s): daily volume shifted %+.1f%% and success rate shifted %+.1f pp (%d prior vs %d recent txns).",
          hist.periodLabel(), hist.volumeChangePct(), hist.successRateDeltaPp(),
          hist.priorTxCount(), hist.recentTxCount()));
    }
    boolean hold = PredictionReliability.INSUFFICIENT_DATA.name().equals(dq.modelReliability())
        || PredictionReliability.UNSUPPORTED_PROFILE.name().equals(dq.modelReliability());
    if (!hold) {
      patterns.add(String.format(Locale.ROOT,
          "Tribuo ML Ensemble [%s] mapped merchant to cluster '%s' and opportunity '%s' (class score %.1f%%; behavioral anomaly=%s).",
          p.reliabilityStatus(), p.merchantSegment(), p.opportunityType(),
          p.opportunityConfidence() * 100.0, p.anomalous()));
    }

    List<String> possible = new ArrayList<>();
    if (f.highTicketFailureRate() > DecisionThresholds.STABLE_MAX_FAIL_SHARE
        || CAT_HIGH_TICKET.equals(winner.recommendationCategory())) {
      possible.add("Recorded reasons may need verification against provider logs and final payment status.");
      if (cashEvidencePresent) {
        possible.add("Note: Uploaded records include cash/counter tenders alongside digital failures; buyer cash fallback may be occurring for higher tickets.");
      } else {
        possible.add("Note: Offline cash payments were not present in the uploaded digital ledger, so customer switch to cash cannot be concluded.");
      }
    }
    if (f.pendingSettlementInr() > 5000.0
        || f.avgSettlementDelayHours() > DecisionThresholds.SETTLEMENT_DELAY_MIN_HOURS) {
      possible.add("Hypothesis: Longer clearing cycles (~" + Math.round(f.avgSettlementDelayHours())
          + "h) may delay working capital replenishment if supplier payouts are due daily.");
    }
    if (f.cardOtherShare() > 0.30) {
      possible.add("Hypothesis: Non-UPI concentration (" + String.format(Locale.ROOT, "%.1f%%", f.cardOtherShare() * 100.0)
          + ") may reflect customer preference for cards/netbanking or lack of prominent UPI QR prompts at checkout.");
    }
    if (possible.isEmpty()) {
      possible.add("Note: Current digital acceptance metrics align with healthy steady operations; continue monitoring period trends.");
    }
    for (String explanation : possible) {
      ComplianceGuardrail.assertNoUnsupportedCashClaim(explanation, cashEvidencePresent);
    }

    List<String> recommendedActions = new ArrayList<>();
    recommendedActions.add(winner.title() + " [" + winner.recommendationCategory() + "]");
    if (CAT_HIGH_TICKET.equals(winner.recommendationCategory())) recommendedActions.add(failures.advice());
    recommendedActions.add(preferredRationale);

    List<String> expectedOutcomes = new ArrayList<>();
    expectedOutcomes.add(winner.expectedBenefit());
    if (!hold) {
      expectedOutcomes.add(String.format(Locale.ROOT,
          "30-day volume forecast (conformal model estimate, not guaranteed) ₹%.0f (predictive band ₹%.0f – ₹%.0f).",
          p.projected30dVolumeInr(), p.forecastLowerInr(), p.forecastUpperInr()));
    }

    List<String> limitations = new ArrayList<>();
    limitations.add("Data Quality is " + dq.dataQualityStatus() + " and Model Reliability is " + dq.modelReliability() + ".");
    for (String imp : dq.impactSummary()) {
      limitations.add(imp);
    }
    limitations.add(SCORE_NOTE);
    limitations.add("ML predictions come from synthetic merchant cohorts (SYNTHETIC_CHRONO_LEDGER_V2, v" + p.modelVersion()
        + "); empirical held-out conformal coverage is ~73.4% (not guaranteed 80%) and behavioral anomaly recall is 52%.");
    limitations.add("Observed changes alone cannot establish causal impact and no external industry benchmarks were fabricated.");
    if (!cashEvidencePresent) {
      limitations.add("Offline cash payments were not present in the uploaded digital ledger; "
          + "a customer switch to cash cannot be concluded from this data.");
    }

    return new StructuredEvidence(observed, patterns, possible, recommendedActions, expectedOutcomes, limitations);
  }

  private String buildPreferredRationale(
      RecommendationAlternative winner,
      List<RecommendationAlternative> all,
      MlPrediction p,
      DataQualityReport dq) {
    if (CAT_INSUFFICIENT.equals(winner.recommendationCategory())) {
      return "Chosen over all active products because ledger volume/span is insufficient (" + dq.dataQualityStatus()
          + "), blocking unreliable financial product advice.";
    }
    if (CAT_NO_ACTION.equals(winner.recommendationCategory())
        && PredictionReliability.UNSUPPORTED_PROFILE.name().equals(dq.modelReliability())) {
      return "Out-of-distribution safeguard overrode model product classes so an unfamiliar merchant profile does not receive an uncalibrated recommendation.";
    }
    long eligibleCount = all.stream().filter(RecommendationAlternative::eligible).count();
    String advisory = PredictionReliability.LOW_CONFIDENCE.name().equals(dq.modelReliability())
        ? String.join(" ", dq.impactSummary()) + " " : "";
    return advisory
        + String.format(Locale.ROOT,
            "%s ranked first among %d eligible options (rule score %d). Tribuo predicted %s with a class score of %.1f%%. ",
            winner.recommendationCategory(), eligibleCount, winner.priorityScore(),
            p.opportunityType(), p.opportunityConfidence() * 100.0) + SCORE_NOTE;
  }

  private String determineRiskLevel(
      RecommendationAlternative winner,
      MerchantFeatures f,
      MlPrediction p,
      boolean eligibleAbove1L,
      DataQualityReport dq) {
    if (CAT_INSUFFICIENT.equals(winner.recommendationCategory())
        || CAT_NO_ACTION.equals(winner.recommendationCategory())
        || CAT_STABLE.equals(winner.recommendationCategory())) {
      return "LOW";
    }
    String level;
    if (CAT_HIGH_TICKET.equals(winner.recommendationCategory()) && (p.anomalous() || eligibleAbove1L)) {
      level = "HIGH";
    } else if (p.anomalous() || CAT_SETTLEMENT.equals(winner.recommendationCategory())
        || CAT_UPI_GROWTH.equals(winner.recommendationCategory()) || f.failedShare() > 0.08) {
      level = "MEDIUM";
    } else {
      level = "LOW";
    }
    if ("HIGH".equals(level) && (QUALITY_NEEDS_ATTENTION.equals(dq.dataQualityStatus())
        || p.reliabilityStatus() == PredictionReliability.LOW_CONFIDENCE)) {
      return "MEDIUM";
    }
    return level;
  }

  static String benefitAssumption(String category) {
    if (category == null) return "No recovery assumption available.";
    return switch (category) {
      case CAT_HIGH_TICKET -> "Scenario assumes 65% of failed UPI value above ₹2,000 in the last 30 ledger days "
          + "as an optimistic case; 25% conservative and 50% base cases are also shown. "
          + "Hypothetical only. Actual recovery is unknown and cannot be attributed to a product.";
      case CAT_SETTLEMENT -> "Hypothetical liquidity scenario: 50% conservative, 70% base and 85% optimistic "
          + "of pending settlements. No added revenue assumed.";
      case CAT_UPI_GROWTH -> "Hypothetical payment mix shift: 6% conservative, 10% base and 12% optimistic "
          + "of observed non-UPI volume. No savings assumed.";
      default -> "No additional revenue is assumed.";
    };
  }

  private String scenarioBenefit(String category, MerchantFeatures f, BigDecimal atRiskVolume) {
    if (CAT_HIGH_TICKET.equals(category)
        && (atRiskVolume == null || atRiskVolume.compareTo(BigDecimal.ZERO) <= 0)
        && f != null && f.highTicketFailedCount() > 0) {
      return "No failed >₹2,000 UPI attempts recorded; ₹0.00 UPI recovery scenario.";
    }
    ScenarioRange range = scenarioRange(category, f, atRiskVolume);
    return benefitAssumption(category)
        + " Illustrative scenarios: conservative ₹" + range.conservative()
        + ", base ₹" + range.base() + ", optimistic ₹" + range.optimistic()
        + ". The reported amount uses the optimistic assumption; none of these is a forecast.";
  }

  /** Backward-compatible reported amount: the optimistic scenario, not a point forecast. */
  private BigDecimal scenarioAmount(String category, MerchantFeatures f, BigDecimal atRiskVolume) {
    return scenarioRange(category, f, atRiskVolume).optimistic();
  }

  private record ScenarioRange(BigDecimal conservative, BigDecimal base, BigDecimal optimistic) {}

  private ScenarioRange scenarioRange(String category, MerchantFeatures f, BigDecimal atRiskVolume) {
    BigDecimal principal = switch (category) {
      case CAT_HIGH_TICKET -> atRiskVolume == null ? BigDecimal.ZERO : atRiskVolume;
      case CAT_SETTLEMENT -> BigDecimal.valueOf(f.pendingSettlementInr());
      case CAT_UPI_GROWTH -> BigDecimal.valueOf(f.nonUpiVolumeInr());
      default -> BigDecimal.ZERO;
    };
    double[] rates = switch (category) {
      case CAT_HIGH_TICKET -> new double[] {0.25, 0.50, 0.65};
      case CAT_SETTLEMENT -> new double[] {0.50, 0.70, 0.85};
      case CAT_UPI_GROWTH -> new double[] {0.06, 0.10, 0.12};
      default -> new double[] {0, 0, 0};
    };
    BigDecimal[] amounts = new BigDecimal[rates.length];
    for (int i = 0; i < rates.length; i++) {
      amounts[i] = principal.multiply(BigDecimal.valueOf(rates[i]))
          .max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }
    return new ScenarioRange(amounts[0], amounts[1], amounts[2]);
  }

  private double round1(double v) {
    return Math.round(v * 10.0) / 10.0;
  }
}
