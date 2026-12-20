package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.ShareTrend;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantAlertService.MerchantAlert;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Deterministic, PII-free Weekly Business Review intelligence computed strictly from persisted
 * workspace transactions, recommendations, alerts, and consent state. Zero external LLM calls.
 */
@Service
public class WeeklyIntelligenceService {

  public static final double MIN_PROVIDER_COVERAGE_PCT = PaymentMixAnalyticsService.MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT;
  private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final Set<String> APPROVED_STATUSES = Set.of(
      CopilotRecommendation.STATUS_APPROVED,
      CopilotRecommendation.STATUS_ACTIVATED,
      CopilotRecommendation.STATUS_COMPLETED
  );

  public record MethodShareItem(
      String method,
      long txCount,
      BigDecimal volumeInr,
      double sharePct
  ) {
  }

  public record ProviderShareItem(
      String provider,
      long txCount,
      BigDecimal volumeInr,
      double sharePct
  ) {
  }

  public record FailureCauseSummary(
      String reason,
      long count,
      BigDecimal failedVolumeInr
  ) {
  }

  public record ApprovedActionSummary(
      Long recommendationId,
      String category,
      String actionTitle,
      String status,
      LocalDateTime decidedAt,
      BigDecimal projectedRetainedMonthlyInr,
      BigDecimal actualMeasuredImpactInr
  ) {
  }

  public record AlertDigest(
      String alertKey,
      String severity,
      String title,
      String evidenceSummary
  ) {
  }

  public record RecommendedNextAction(
      String title,
      String category,
      String rationale,
      String source
  ) {
  }

  public record AcceptanceSummary(
      int transactionCount,
      int successfulCount,
      int failedCount,
      int pendingCount,
      BigDecimal successfulVolumeInr,
      BigDecimal attemptedVolumeInr,
      BigDecimal avgTicketInr,
      double successRatePct,
      double failureRatePct,
      Double highTicketFailureRatePct
  ) {
  }

  public record PaymentMixSummary(
      double upiSharePct,
      double nonUpiSharePct,
      double providerAttributionCoveragePct,
      boolean paytmShareAvailable,
      Double paytmSharePct,
      Double otherKnownProviderSharePct,
      double unknownProviderSharePct,
      String summaryNote,
      List<MethodShareItem> methodBreakdown,
      List<ProviderShareItem> providerDistribution,
      ShareTrend shareTrend
  ) {
  }

  public record FailureAndSettlementSummary(
      List<FailureCauseSummary> topFailureReasons,
      boolean settlementDataObserved,
      long pendingSettlementCount,
      BigDecimal pendingSettlementInr,
      long discrepancyCount,
      Double avgSettlementDelayHours,
      List<AlertDigest> alerts,
      String summaryNote
  ) {
  }

  public record PeriodComparisonSummary(
      boolean comparisonAvailable,
      String periodLabel,
      int priorTxCount,
      int recentTxCount,
      Double volumeChangePct,
      Double successRateDeltaPp,
      Double paytmShareDeltaPp,
      List<String> observedChanges,
      String availabilityNote
  ) {
  }

  public record WeeklySummaryResponse(
      String merchantId,
      String merchantName,
      boolean syntheticData,
      String dataOriginLabel,
      LocalDateTime periodStart,
      LocalDateTime periodEnd,
      int observedDays,
      String dataFreshnessLabel,
      AcceptanceSummary acceptance,
      PaymentMixSummary paymentMix,
      FailureAndSettlementSummary failuresAndSettlements,
      int recommendationCount,
      int approvedOrCompletedCount,
      int pendingApprovalCount,
      List<ApprovedActionSummary> approvedActions,
      PeriodComparisonSummary periodComparison,
      RecommendedNextAction recommendedNextAction,
      LocalDateTime generatedAt
  ) {
  }

  private final TransactionRepository txRepo;
  private final CopilotRecommendationRepository recRepo;
  private final MerchantUserRepository userRepo;
  private final MerchantAlertService alertService;
  private final ConsentService consentService;
  private final MerchantFeatureExtractor featureExtractor;
  private final PaymentMixAnalyticsService paymentMixService;

  public WeeklyIntelligenceService(
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      MerchantUserRepository userRepo,
      MerchantAlertService alertService,
      ConsentService consentService) {
    this(txRepo, recRepo, userRepo, alertService, consentService, new MerchantFeatureExtractor());
  }

  public WeeklyIntelligenceService(
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      MerchantUserRepository userRepo,
      MerchantAlertService alertService,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor) {
    this(txRepo, recRepo, userRepo, alertService, consentService, featureExtractor,
        new PaymentMixAnalyticsService(txRepo, userRepo, consentService));
  }

  @Autowired
  public WeeklyIntelligenceService(
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      MerchantUserRepository userRepo,
      MerchantAlertService alertService,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      PaymentMixAnalyticsService paymentMixService) {
    this.paymentMixService = paymentMixService;
    this.txRepo = txRepo;
    this.recRepo = recRepo;
    this.userRepo = userRepo;
    this.alertService = alertService;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor != null ? featureExtractor : new MerchantFeatureExtractor();
  }

  public WeeklySummaryResponse getWeeklySummary(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    boolean isSynthetic = mid != null && mid.startsWith("SYNTH_");

    List<Transaction> collections = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid)
        .stream()
        .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .toList();
    return summarizeLedger(ownerSub, user, mid, isSynthetic, collections, alertService.evaluateLedger(mid, collections));
  }

  WeeklySummaryResponse summarizeLedger(String ownerSub, MerchantUser user, String mid, boolean isSynthetic,
      List<Transaction> collections, List<MerchantAlert> alerts) {
    List<CopilotRecommendation> recs = recRepo.findByMerchantIdAndOwnerSubOrderByCreatedAtDesc(mid, ownerSub);
    return buildSummary(user, mid, isSynthetic, collections, recs, alerts);
  }

  WeeklySummaryResponse buildSummary(
      MerchantUser user,
      String mid,
      boolean isSynthetic,
      List<Transaction> collections,
      List<CopilotRecommendation> recs,
      List<MerchantAlert> rawAlerts) {

    LocalDateTime now = LocalDateTime.now();
    MerchantFeatures f = featureExtractor.extract(collections);

    LocalDateTime periodStart = collections.stream()
        .map(Transaction::getTransactionTime)
        .filter(Objects::nonNull)
        .min(LocalDateTime::compareTo)
        .orElse(null);
    LocalDateTime periodEnd = collections.stream()
        .map(Transaction::getTransactionTime)
        .filter(Objects::nonNull)
        .max(LocalDateTime::compareTo)
        .orElse(null);

    String freshnessLabel = periodEnd != null
        ? "Batch upload snapshot (latest record: " + periodEnd.format(TS_FMT)
            + "; not continuous live monitoring)"
        : "No transaction batch uploaded yet (batch-only workspace, not continuous live monitoring)";

    AcceptanceSummary acceptance = buildAcceptance(collections, f);
    PaymentMixSummary paymentMix = buildPaymentMix(mid, collections, f);
    FailureAndSettlementSummary failures = buildFailuresAndSettlements(collections, rawAlerts);

    List<ApprovedActionSummary> approvedActions = recs.stream()
        .filter(r -> r.getStatus() != null && APPROVED_STATUSES.contains(r.getStatus().toUpperCase(Locale.ROOT)))
        .map(r -> new ApprovedActionSummary(
            r.getId(),
            r.getRecommendationCategory() != null ? r.getRecommendationCategory() : r.getOpportunityType(),
            r.getActionTitle(),
            r.getStatus(),
            r.getDecidedAt() != null ? r.getDecidedAt() : r.getApprovedAt(),
            r.getProjectedRetainedMonthlyInr(),
            r.getActualMeasuredImpactInr()))
        .toList();

    int pendingCount = (int) recs.stream()
        .filter(r -> CopilotRecommendation.STATUS_PENDING.equalsIgnoreCase(r.getStatus()))
        .count();

    PeriodComparisonSummary comparison = buildPeriodComparison(collections, f);
    RecommendedNextAction nextAction = chooseNextAction(collections, acceptance, recs, rawAlerts, paymentMix);

    return new WeeklySummaryResponse(
        mid,
        user.getMerchantName(),
        isSynthetic,
        isSynthetic ? "SYNTHETIC_DEMONSTRATION_DATA" : "UPLOADED_WORKSPACE_LEDGER",
        periodStart,
        periodEnd,
        f.observedDays(),
        freshnessLabel,
        acceptance,
        paymentMix,
        failures,
        recs.size(),
        approvedActions.size(),
        pendingCount,
        approvedActions,
        comparison,
        nextAction,
        now
    );
  }

  private AcceptanceSummary buildAcceptance(List<Transaction> collections, MerchantFeatures f) {
    int total = collections.size();
    int success = 0;
    int failed = 0;
    int pending = 0;
    BigDecimal attemptedVol = BigDecimal.ZERO;
    BigDecimal successVol = BigDecimal.ZERO;

    for (Transaction tx : collections) {
      BigDecimal amt = safePositive(tx.getAmount());
      attemptedVol = attemptedVol.add(amt);
      String st = safeUpper(tx.getStatus());
      if ("SUCCESS".equals(st)) {
        success++;
        successVol = successVol.add(amt);
      } else if ("PENDING".equals(st)) {
        pending++;
      } else if ("FAILED".equals(st) || "CANCELLED".equals(st) || "ABANDONED".equals(st)) {
        failed++;
      }
    }

    int reported = success + failed + pending;
    double successRatePct = reported > 0 ? success * 100.0 / reported : 0.0;
    double failureRatePct = reported > 0 ? failed * 100.0 / reported : 0.0;
    BigDecimal avgTicket = success > 0
        ? successVol.divide(BigDecimal.valueOf(success), 2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO;
    Double highTicketFailPct = reported == total && f.highTicketOver2kCount() > 0
        ? round2(f.highTicketFailureRate() * 100.0)
        : null;

    return new AcceptanceSummary(
        total,
        success,
        failed,
        pending,
        successVol.setScale(2, RoundingMode.HALF_UP),
        attemptedVol.setScale(2, RoundingMode.HALF_UP),
        avgTicket,
        successRatePct,
        failureRatePct,
        highTicketFailPct
    );
  }

  private PaymentMixSummary buildPaymentMix(String mid, List<Transaction> collections, MerchantFeatures f) {
    int total = collections.size();
    if (total == 0) {
      return new PaymentMixSummary(
          0.0, 0.0, 0.0, false, null, null, 100.0,
          "No transactions available to compute payment mix or Paytm provider share.",
          List.of(), List.of(), null);
    }

    var mix = paymentMixService.analyzeTransactions(mid, collections);
    var methods = mix.paymentMethods().stream()
        .map(m -> new MethodShareItem(m.paymentMethod(), m.count(), m.valueInr(), m.countSharePct()))
        .sorted(Comparator.comparingLong(MethodShareItem::txCount).reversed())
        .toList();
    var providers = mix.providers().stream()
        .map(p -> new ProviderShareItem(p.provider(), p.count(), p.valueInr(), p.countShareOfAllPct()))
        .toList();

    long knownNonUpi = collections.stream().filter(MerchantAlertService::isKnownNonUpi).count();
    return new PaymentMixSummary(
        round2(f.upiCountShare() * 100.0), round2(knownNonUpi * 100.0 / total),
        mix.providerValueCoveragePct(), mix.paytmPaymentSharePct() != null,
        mix.paytmPaymentSharePct(), mix.otherProviderSharePct(), mix.unknownProviderSharePct(),
        mix.paytmShareExplanation(), methods, providers, mix.shareTrend());
  }

  private FailureAndSettlementSummary buildFailuresAndSettlements(
      List<Transaction> collections,
      List<MerchantAlert> rawAlerts) {

    Map<String, long[]> reasonCounts = new LinkedHashMap<>();
    Map<String, BigDecimal> reasonVols = new LinkedHashMap<>();
    long discrepancyCount = 0;
    long unknownStatusCount = 0;
    long settledCount = 0;

    for (Transaction tx : collections) {
      String st = safeUpper(tx.getStatus());
      if ("FAILED".equals(st) || "CANCELLED".equals(st) || "ABANDONED".equals(st)) {
        String reason = (tx.getFailureReason() != null && !tx.getFailureReason().isBlank())
            ? tx.getFailureReason().trim()
            : "UNSPECIFIED_FAILURE";
        reasonCounts.computeIfAbsent(reason, k -> new long[] {0L})[0]++;
        reasonVols.merge(reason, safePositive(tx.getAmount()), BigDecimal::add);
      }
      if ("UNKNOWN".equals(st)) unknownStatusCount++;
      if (!"SUCCESS".equals(st)) continue;
      String setl = safeUpper(tx.getSettlementStatus());
      if ("SETTLED".equals(setl)) settledCount++;
      if ("DISCREPANCY".equals(setl) || "UNMATCHED".equals(setl)) {
        discrepancyCount++;
      }
    }

    List<FailureCauseSummary> topReasons = reasonCounts.entrySet().stream()
        .map(e -> new FailureCauseSummary(
            e.getKey(),
            e.getValue()[0],
            reasonVols.getOrDefault(e.getKey(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)))
        .sorted(Comparator.comparingLong(FailureCauseSummary::count).reversed())
        .limit(3)
        .toList();

    List<AlertDigest> alerts = (rawAlerts == null ? List.<MerchantAlert>of() : rawAlerts).stream()
        .map(a -> new AlertDigest(a.alertKey(), a.severity(), a.title(), a.evidenceSummary()))
        .toList();

    var pending = ReconciliationService.pendingSettlement(collections);
    Double delay = ReconciliationService.observedDelayHours(collections);
    boolean observed = pending.count() + discrepancyCount + settledCount > 0 || delay != null;
    BigDecimal pendingInr = observed ? pending.netAmount() : null;
    Double avgDelay = delay == null ? null : round2(delay);

    String summaryNote;
    if (collections.isEmpty()) {
      summaryNote = "No transactions available to inspect failures or settlements.";
    } else if (!observed) {
      summaryNote = "Settlement data unavailable in the uploaded ledger.";
    } else {
      summaryNote = String.format(Locale.ROOT,
          "Pending settlement after recorded fees is INR %.2f across %d order(s). %d discrepancy/unmatched item(s).",
          pendingInr, pending.count(), discrepancyCount);
      if (delay == null) summaryNote += " Settlement timing unavailable.";
    }
    if (unknownStatusCount > 0) {
      summaryNote += " Payment status unknown for " + unknownStatusCount + " receipt(s). "
          + (unknownStatusCount == collections.size() ? "Acceptance rates unavailable."
              : "Acceptance rates use reported statuses only.");
    }

    return new FailureAndSettlementSummary(
        topReasons,
        observed,
        pending.count(),
        pendingInr,
        discrepancyCount,
        avgDelay,
        alerts,
        summaryNote
    );
  }

  private PeriodComparisonSummary buildPeriodComparison(List<Transaction> collections, MerchantFeatures f) {
    if (collections.stream().anyMatch(t -> "UNKNOWN".equalsIgnoreCase(t.getStatus()))) {
      return new PeriodComparisonSummary(false, "Incomplete payment statuses",
          f.priorWindowTxCount(), f.recentWindowTxCount(), null, null, null, List.of(),
          "Payment statuses are missing. Period comparisons are unavailable.");
    }
    if (collections.size() < 4 || f.priorWindowTxCount() < 2 || f.recentWindowTxCount() < 2) {
      return new PeriodComparisonSummary(
          false,
          "Insufficient history",
          f.priorWindowTxCount(),
          f.recentWindowTxCount(),
          null,
          null,
          null,
          List.of(),
          "At least 4 transactions split across prior and recent windows are needed for period-over-period comparison."
      );
    }

    double successDeltaPp = round2((f.recentSuccessRate() - f.priorSuccessRate()) * 100.0);

    // Match the time windows used for acceptance, including uneven transaction counts.
    List<Transaction> sorted = collections.stream()
        .sorted(Comparator.comparing(
            Transaction::getTransactionTime,
            Comparator.nullsLast(Comparator.naturalOrder())))
        .toList();
    int midIdx = f.priorWindowTxCount();
    List<Transaction> priorHalf = sorted.subList(0, midIdx);
    List<Transaction> recentHalf = sorted.subList(midIdx, sorted.size());
    var prior = paymentMixService.analyzeTransactions(priorHalf.get(0).getMerchantId(), priorHalf);
    var recent = paymentMixService.analyzeTransactions(recentHalf.get(0).getMerchantId(), recentHalf);
    Double paytmDeltaPp = null;
    if (prior.providerValueCoveragePct() >= MIN_PROVIDER_COVERAGE_PCT
        && recent.providerValueCoveragePct() >= MIN_PROVIDER_COVERAGE_PCT
        && prior.paytmPaymentSharePct() != null && recent.paytmPaymentSharePct() != null) {
      paytmDeltaPp = round2(recent.paytmPaymentSharePct() - prior.paytmPaymentSharePct());
    }

    // Compare recorded successful amounts directly. The ML growth feature is capped.
    List<String> changes = new ArrayList<>();
    BigDecimal priorVolume = prior.successfulValueInr();
    Double volChangePct = null;
    if (priorVolume.signum() > 0) {
      volChangePct = recent.successfulValueInr().subtract(priorVolume).movePointRight(2)
          .divide(priorVolume, 2, RoundingMode.HALF_UP).doubleValue();
      changes.add(String.format(Locale.ROOT, "Successful payment volume changed by %+.2f%%.", volChangePct));
    } else {
      changes.add("Percentage change unavailable because the prior window had no successful volume.");
    }
    changes.add(String.format(Locale.ROOT,
        "Acceptance success rate moved by %+.2f percentage points (%.1f%% prior -> %.1f%% recent).",
        successDeltaPp, f.priorSuccessRate() * 100.0, f.recentSuccessRate() * 100.0));
    if (paytmDeltaPp != null) {
      changes.add(String.format(Locale.ROOT,
          "Paytm attributed share shifted by %+.2f percentage points between prior and recent periods.",
          paytmDeltaPp));
    } else {
      changes.add("Paytm provider share shift unavailable because explicit provider attribution coverage is below 50% in one or both halves.");
    }

    return new PeriodComparisonSummary(
        true,
        "Recent half vs prior half",
        f.priorWindowTxCount(),
        f.recentWindowTxCount(),
        volChangePct,
        successDeltaPp,
        paytmDeltaPp,
        changes,
        "Observed changes compare the recent half of the uploaded workspace ledger against the earlier half; correlation does not prove causation."
    );
  }

  private RecommendedNextAction chooseNextAction(
      List<Transaction> collections,
      AcceptanceSummary acceptance,
      List<CopilotRecommendation> recs,
      List<MerchantAlert> alerts,
      PaymentMixSummary mix) {

    int reported = acceptance.successfulCount() + acceptance.failedCount() + acceptance.pendingCount();
    if (reported < collections.size() && reported < DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      return new RecommendedNextAction(
          "Upload a ledger with payment statuses", "DATA_READINESS",
          "Only " + reported + " receipts have a reported payment status.", "WORKSPACE_DATA_GATE");
    }
    if (collections.size() < DecisionThresholds.MIN_TXNS_FOR_INFERENCE) {
      return new RecommendedNextAction(
          "Upload at least 5 collection transactions",
          "DATA_READINESS",
          "Observed " + collections.size() + " receipt transaction(s). Minimum 5 valid rows are required for reliable weekly intelligence.",
          "WORKSPACE_DATA_GATE"
      );
    }

    CopilotRecommendation latest = recs.isEmpty() ? null : recs.get(0);
    if (latest != null && CopilotRecommendation.STATUS_PENDING.equalsIgnoreCase(latest.getStatus())) {
      return new RecommendedNextAction(
          "Review & decide on Recommendation #" + latest.getId() + ": " + latest.getActionTitle(),
          latest.getRecommendationCategory() != null ? latest.getRecommendationCategory() : latest.getOpportunityType(),
          latest.getMerchantBenefitSummary(),
          "COPILOT_RECOMMENDATION"
      );
    }
    if (latest != null && CopilotRecommendation.STATUS_APPROVED.equalsIgnoreCase(latest.getStatus())) {
      return new RecommendedNextAction(
          "Activate & upload post-intervention CSV for Recommendation #" + latest.getId(),
          latest.getRecommendationCategory() != null ? latest.getRecommendationCategory() : latest.getOpportunityType(),
          "You approved \"" + latest.getActionTitle() + "\". Simulate activation and upload a newer ledger to measure before/after impact.",
          "IMPACT_WORKFLOW"
      );
    }
    if (latest == null) {
      return new RecommendedNextAction(
          "Run AI Business Analysis & Recommend",
          "ML_OPPORTUNITY_SCAN",
          "Your workspace has " + collections.size() + " transactions ready for Tribuo segmentation and commercial opportunity scoring.",
          "COPILOT_ANALYSIS"
      );
    }

    if (!mix.paytmShareAvailable()) {
      return new RecommendedNextAction(
          "Include explicit payment_provider metadata in future CSV exports",
          "ATTRIBUTION_COVERAGE",
          String.format(Locale.ROOT,
              "Only %.1f%% of successful value has explicit provider attribution; adding payment_provider unlocks accurate Paytm share tracking.",
              mix.providerAttributionCoveragePct()),
          "PAYMENT_MIX_COVERAGE"
      );
    }

    if (alerts != null && !alerts.isEmpty() && !"NO_ACTION_REQUIRED".equals(alerts.get(0).alertKey())) {
      MerchantAlert top = alerts.get(0);
      return new RecommendedNextAction(
          top.title(),
          top.alertKey(),
          top.evidenceSummary(),
          "OPERATIONAL_ALERT"
      );
    }

    return new RecommendedNextAction(
        "Maintain current acceptance and review weekly uploads",
        "STABLE_HEALTHY_ACCEPTANCE",
        String.format(Locale.ROOT,
            "Success rate is %.1f%% across %d transactions with no critical anomalies flagged.",
            acceptance.successRatePct(), reported),
        "HEALTHY_BASELINE"
    );
  }

  private BigDecimal safePositive(BigDecimal val) {
    if (val == null || val.compareTo(BigDecimal.ZERO) <= 0) {
      return BigDecimal.ZERO;
    }
    return val;
  }

  private String safeUpper(String s) {
    return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
  }

  private double round2(double v) {
    if (!Double.isFinite(v)) return 0.0;
    return Math.round(v * 100.0) / 100.0;
  }

}
