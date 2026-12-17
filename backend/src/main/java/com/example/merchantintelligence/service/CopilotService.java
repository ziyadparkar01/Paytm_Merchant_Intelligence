package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.CopilotStatusResponse;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.ModelManifest;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Core Merchant Growth Copilot orchestrating privacy-safe 16-feature extraction,
 * mandatory Java-native Oracle Tribuo ML inference (K-Means, One-Class SVM,
 * Logistic Regression, Linear Trend), evidence-grounded observed vs hypothesized
 * explanations, RBI/NPCI/DPDP compliance checks, and explicit human approval.
 */
@Service
public class CopilotService {

  private static final BigDecimal MONTHLY_ELIGIBILITY_THRESHOLD = new BigDecimal("100000.00");
  private static final BigDecimal LARGE_UPI_TICKET_THRESHOLD = new BigDecimal("2000.00");
  private static final BigDecimal SCENARIO_MDR_RATE = new BigDecimal("0.003"); // 0.30% announced scenario

  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final CopilotRecommendationRepository recRepo;
  private final ConsentService consentService;
  private final MerchantFeatureExtractor featureExtractor;
  private final MlModelRegistry mlModelRegistry;
  private final ObjectMapper objectMapper;

  public CopilotService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      CopilotRecommendationRepository recRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry,
      ObjectMapper objectMapper) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.recRepo = recRepo;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor;
    this.mlModelRegistry = mlModelRegistry;
    this.objectMapper = objectMapper;
  }

  public CopilotStatusResponse getStatus(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String mid = user.getActiveMerchantId();
    List<Transaction> all = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    long merchantReceipts = all.stream().filter(t -> !isConsumerOutgoing(t)).count();
    boolean ready = mlModelRegistry.isReady();
    ModelManifest manifest = mlModelRegistry.getManifest().orElse(null);

    return new CopilotStatusResponse(
        consentService.hasActiveConsent(ownerSub),
        ready,
        manifest != null ? manifest.modelName() : "NONE",
        all.size(),
        merchantReceipts,
        mlModelRegistry.getStatus().name(),
        manifest != null ? manifest.modelVersion() : "NONE",
        manifest != null ? manifest.datasetOrigin() : "NONE",
        mlModelRegistry.getLastError()
    );
  }

  public Map<String, Object> getModelInfo() {
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("status", mlModelRegistry.getStatus().name());
    info.put("ready", mlModelRegistry.isReady());
    info.put("modelPath", mlModelRegistry.getModelPath());
    info.put("error", mlModelRegistry.getLastError());
    mlModelRegistry.getManifest().ifPresent(m -> info.put("manifest", m));
    return info;
  }

  public List<CopilotRecommendationResponse> listRecommendations(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    return recRepo.findByMerchantIdOrderByCreatedAtDesc(user.getActiveMerchantId()).stream()
        .map(CopilotRecommendationResponse::from)
        .toList();
  }

  public CopilotRecommendationResponse getRecommendation(String ownerSub, Long recommendationId) {
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));
    return CopilotRecommendationResponse.from(rec);
  }

  public CopilotRecommendationResponse analyzeAndRecommend(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);

    if (!mlModelRegistry.isReady()) {
      throw new AiCoreUnavailableException(
          "Central Java ML models are unavailable (" + mlModelRegistry.getStatus()
              + "). No fallback rules are permitted: " + mlModelRegistry.getLastError());
    }

    MerchantUser user = loadUser(ownerSub);
    String mid = user.getActiveMerchantId();
    List<Transaction> all = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    List<Transaction> collections = all.stream().filter(t -> !isConsumerOutgoing(t)).toList();
    if (collections.isEmpty()) {
      throw new IllegalArgumentException(
          "No merchant payment collection transactions found in this workspace. Upload a merchant CSV/PDF statement first.");
    }

    MerchantFeatures features = featureExtractor.extract(collections);
    MlPrediction prediction = mlModelRegistry.predict(features);
    LedgerMetrics ledger = computeLedgerMetrics(collections);

    List<String> observedFacts = buildObservedFacts(features, ledger, prediction);
    List<String> possibleExplanations = buildPossibleExplanations(features, ledger, prediction);

    RecommendationPlan plan = buildCompliantPlan(features, ledger, prediction);

    ComplianceGuardrail.assertCompliant(
        plan.recommendedAction(),
        plan.whySummary(),
        plan.actionTitle(),
        plan.actionRationale(),
        plan.benefitSummary()
    );

    LocalDateTime now = LocalDateTime.now();
    CopilotRecommendation entity = new CopilotRecommendation(
        mid,
        ownerSub,
        ledger.eligibleAbove1L(),
        ledger.monthlyUpiVolume(),
        ledger.largeUpiCount(),
        ledger.largeUpiVolume(),
        ledger.atRiskCount(),
        ledger.atRiskVolume(),
        ledger.projectedMdrCost(),
        plan.riskLevel(),
        plan.whySummary(),
        plan.recommendedAction(),
        plan.actionTitle(),
        plan.actionRationale(),
        plan.benefitSummary(),
        plan.projectedRetainedMonthlyInr(),
        "RBI/NPCI compliant: zero customer surcharge, no bill splitting; DPDP 16-feature anonymized telemetry.",
        prediction.modelName() + " v" + prediction.modelVersion(),
        now
    );

    entity.enrichMlAnalysis(
        truncate(prediction.merchantSegment(), 64),
        truncate(prediction.opportunityType(), 64),
        prediction.anomalous(),
        Double.isFinite(prediction.anomalyScore()) ? prediction.anomalyScore() : 0.0,
        Double.isFinite(prediction.opportunityConfidence()) ? prediction.opportunityConfidence() : 0.5,
        safeMoney(prediction.projected30dVolumeInr()),
        safeMoney(prediction.forecastLowerInr()),
        safeMoney(prediction.forecastUpperInr()),
        toJson(observedFacts),
        toJson(possibleExplanations),
        toJson(prediction.topZScoreDrivers()),
        truncate(prediction.modelVersion(), 32),
        now
    );

    return CopilotRecommendationResponse.from(recRepo.save(entity));
  }

  public CopilotRecommendationResponse approveRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation already finalized as " + rec.getStatus() + ".");
    }

    String outcome = buildApprovedOutcome(rec);
    rec.approve(outcome, LocalDateTime.now());
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse activateRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_APPROVED.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation must be APPROVED before simulated activation (current: " + rec.getStatus() + ").");
    }

    // Check whether new post-decision ledger batches exist to report measured actual delta
    LocalDateTime cutoff = rec.getDecidedAt() != null ? rec.getDecidedAt() : rec.getCreatedAt();
    List<Transaction> postDecisionSuccess = txRepo.findByMerchantIdOrderByTransactionTimeDesc(rec.getMerchantId()).stream()
        .filter(t -> !isConsumerOutgoing(t))
        .filter(t -> "SUCCESS".equalsIgnoreCase(t.getStatus()))
        .filter(t -> t.getTransactionTime() != null && t.getTransactionTime().isAfter(cutoff))
        .toList();

    if (postDecisionSuccess.isEmpty()) {
      rec.activateSimulated(
          "Simulated Activation (Prototype): " + rec.getActionTitle()
              + " recorded as ACTIVATED in workspace " + rec.getMerchantId()
              + ". Projected impact: ₹" + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP)
              + "/mo (model estimate). Actual measured impact: awaiting new post-approval transaction upload.");
    } else {
      BigDecimal measured = postDecisionSuccess.stream()
          .map(Transaction::getAmount)
          .reduce(BigDecimal.ZERO, BigDecimal::add)
          .setScale(2, RoundingMode.HALF_UP);
      rec.completeWithMeasuredImpact(
          measured,
          "Simulated Activation Completed: observed ₹" + measured
              + " across " + postDecisionSuccess.size()
              + " newly ingested successful transactions after approval (vs projected ₹"
              + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP) + "/mo).");
    }

    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse rejectRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation already finalized as " + rec.getStatus() + ".");
    }

    rec.reject("Declined by merchant. No Paytm product or simulated workflow was activated.", LocalDateTime.now());
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  private List<String> buildObservedFacts(
      MerchantFeatures f,
      LedgerMetrics ledger,
      MlPrediction p) {
    List<String> facts = new ArrayList<>();
    facts.add(String.format(Locale.ROOT,
        "Observed %d merchant collection transactions across %d day(s); total successful volume ₹%.0f (estimated 30d digital run-rate ₹%.0f).",
        f.transactionCount(), f.observedDays(), f.totalVolumeInr(), f.monthlyDigitalVolumeInr()));
    facts.add(String.format(Locale.ROOT,
        "UPI represents %.1f%% of transactions (%.1f%% of volume, ₹%.0f), while Card/Wallet/NetBanking accounts for %.1f%%.",
        f.upiCountShare() * 100.0, f.upiValueShare() * 100.0, f.upiVolumeInr(), f.cardOtherShare() * 100.0));
    facts.add(String.format(Locale.ROOT,
        "Average ticket is ₹%.0f (median ₹%.0f); %d orders (%.1f%%) exceed ₹2,000, with %d failed high-ticket attempts (%.1f%% high-ticket failure rate).",
        f.avgTicketInr(), f.medianTicketInr(), Math.round(f.highTicketOver2kCount()),
        f.highTicketOver2kShare() * 100.0, f.highTicketFailedCount(), f.highTicketFailureRate() * 100.0));
    facts.add(String.format(Locale.ROOT,
        "Overall gateway failure rate is %.1f%%, customer-cancelled/abandoned rate is %.1f%%, recent period trend delta is %+.1f%%, and pending settlement is ₹%.0f (avg %.1fh settlement).",
        f.failedShare() * 100.0, f.cancelledAbandonedShare() * 100.0,
        f.recentGrowthRate() * 100.0, f.pendingSettlementInr(), f.avgSettlementDelayHours()));
    if (ledger.eligibleAbove1L()) {
      facts.add(String.format(Locale.ROOT,
          "Estimated monthly UPI volume ₹%.0f exceeds ₹1,00,000; under the announced 0.30%% MDR policy scenario, modeled >₹2,000 UPI fee exposure is ₹%.2f/mo.",
          ledger.monthlyUpiVolume().doubleValue(), ledger.projectedMdrCost().doubleValue()));
    } else {
      facts.add(String.format(Locale.ROOT,
          "Estimated monthly UPI volume ₹%.0f is below the ₹1,00,000 threshold (modeled >₹2,000 MDR exposure is ₹0.00).",
          ledger.monthlyUpiVolume().doubleValue()));
    }
    facts.add(String.format(Locale.ROOT,
        "Tribuo ML Ensemble assigned segment '%s' and opportunity '%s' (confidence %.1f%%, One-Class SVM anomaly=%s).",
        p.merchantSegment(), p.opportunityType(), p.opportunityConfidence() * 100.0, p.anomalous()));
    return facts;
  }

  private List<String> buildPossibleExplanations(
      MerchantFeatures f,
      LedgerMetrics ledger,
      MlPrediction p) {
    List<String> possible = new ArrayList<>();
    String topDriverSummary = p.topZScoreDrivers().entrySet().stream()
        .limit(3)
        .map(e -> e.getKey() + String.format(Locale.ROOT, " (z=%+.2f)", e.getValue()))
        .collect(Collectors.joining(", "));
    possible.add("Top statistical z-score deviations driving the ML classification vs synthetic baseline: " + topDriverSummary + ".");

    if ("HIGH_TICKET_RETENTION".equals(p.opportunityType()) || f.highTicketFailureRate() > 0.08) {
      possible.add("Possible explanation: Elevated failure or abandonment on orders >₹2,000 may indicate UPI per-txn limit friction, bank auth drops, or buyer cash fallback; checkout funnel telemetry would confirm root cause.");
    }
    if ("SETTLEMENT_RECONCILIATION_OPT".equals(p.opportunityType()) || f.pendingSettlementInr() > 15000.0 || f.avgSettlementDelayHours() > 36.0) {
      possible.add("Possible explanation: Extended settlement lag (~" + Math.round(f.avgSettlementDelayHours())
          + "h) and ₹" + Math.round(f.pendingSettlementInr())
          + " pending payout may constrain supplier restocking liquidity.");
    }
    if ("UPI_GROWTH_ENGAGEMENT".equals(p.opportunityType()) || f.cardOtherShare() > 0.35) {
      possible.add("Possible explanation: High reliance on non-UPI rails (" + String.format(Locale.ROOT, "%.1f%%", f.cardOtherShare() * 100.0)
          + ") may incur higher MDR cost if buyers lack a prominent zero-fee UPI or EMI option at checkout.");
    }
    if ("STABLE_HEALTHY_ACCEPTANCE".equals(p.opportunityType()) && !p.anomalous()) {
      possible.add("Possible explanation: High repeat customer rate (" + String.format(Locale.ROOT, "%.1f%%", f.repeatCustomerFrequency() * 100.0)
          + ") and low failure rate (" + String.format(Locale.ROOT, "%.1f%%", f.failedShare() * 100.0)
          + ") align with healthy everyday digital acceptance requiring no urgent product change.");
    }
    possible.add(String.format(Locale.ROOT,
        "Model trend forecast (estimate, not guaranteed): ₹%.0f next 30 days (80%% uncertainty band: ₹%.0f – ₹%.0f).",
        p.projected30dVolumeInr(), p.forecastLowerInr(), p.forecastUpperInr()));
    return possible;
  }

  private RecommendationPlan buildCompliantPlan(
      MerchantFeatures f,
      LedgerMetrics ledger,
      MlPrediction p) {
    String riskLevel;
    if ("HIGH_TICKET_RETENTION".equals(p.opportunityType()) && (p.anomalous() || ledger.eligibleAbove1L())) {
      riskLevel = "HIGH";
    } else if (p.anomalous()
        || "SETTLEMENT_RECONCILIATION_OPT".equals(p.opportunityType())
        || "UPI_GROWTH_ENGAGEMENT".equals(p.opportunityType())) {
      riskLevel = "MEDIUM";
    } else {
      riskLevel = "LOW";
    }

    String whySummary = String.format(Locale.ROOT,
        "ML Segment: %s | Opportunity: %s (%.1f%% confidence, anomaly=%s). "
            + "Observed %d >₹2,000 attempts (%.1f%% fail rate), overall fail+cancel %.1f%%, 30d forecast ₹%.0f (band ₹%.0f–₹%.0f).",
        p.merchantSegment(), p.opportunityType(), p.opportunityConfidence() * 100.0, p.anomalous(),
        Math.round(f.highTicketOver2kCount()), f.highTicketFailureRate() * 100.0,
        (f.failedShare() + f.cancelledAbandonedShare()) * 100.0,
        p.projected30dVolumeInr(), p.forecastLowerInr(), p.forecastUpperInr());

    return switch (p.opportunityType()) {
      case "HIGH_TICKET_RETENTION" -> {
        BigDecimal recoverable = ledger.atRiskVolume()
            .multiply(new BigDecimal("0.65"))
            .max(BigDecimal.valueOf(Math.max(0.0, f.highTicketFailedCount() * f.avgTicketInr() * 0.65)))
            .setScale(2, RoundingMode.HALF_UP);
        yield new RecommendationPlan(
            riskLevel,
            whySummary,
            "UPI_EMI",
            "Enable Zero-Surcharge UPI & Credit EMI on >₹2,000 Orders",
            "ML classifier & One-Class SVM flagged high-ticket failure/abandonment drag alongside slowing growth. "
                + "Offering instant UPI/EMI checkout preserves digital completion on large orders without violating RBI zero-surcharge rules.",
            String.format(Locale.ROOT,
                "Projected (model estimate, not guaranteed): up to ₹%s/mo in high-ticket digital volume preserved across %d elevated-risk orders.",
                recoverable.setScale(0, RoundingMode.HALF_UP), Math.max(1L, ledger.atRiskCount())),
            recoverable
        );
      }
      case "SETTLEMENT_RECONCILIATION_OPT" -> {
        BigDecimal unlockable = BigDecimal.valueOf(Math.max(5000.0, f.pendingSettlementInr() * 0.85))
            .setScale(2, RoundingMode.HALF_UP);
        yield new RecommendationPlan(
            riskLevel,
            whySummary,
            "INSTANT_SETTLEMENT",
            "Activate Priority Same-Day Settlement & Reconciliation",
            "Observed settlement delays (~" + Math.round(f.avgSettlementDelayHours())
                + "h) and ₹" + Math.round(f.pendingSettlementInr())
                + " pending payouts drive anomalous cash-cycle strain in the ML model.",
            String.format(Locale.ROOT,
                "Projected (model estimate, not guaranteed): unlocks ~₹%s/mo in faster same-day working-capital liquidity.",
                unlockable.setScale(0, RoundingMode.HALF_UP)),
            unlockable
        );
      }
      case "UPI_GROWTH_ENGAGEMENT" -> {
        BigDecimal projectedGain = BigDecimal.valueOf(Math.max(6000.0, f.nonUpiVolumeInr() * 0.12))
            .setScale(2, RoundingMode.HALF_UP);
        yield new RecommendationPlan(
            riskLevel,
            whySummary,
            "WORKING_CAPITAL_CREDIT",
            "Offer Merchant Growth Line + Zero-MDR UPI QR Acceptance Push",
            "Non-UPI rails account for " + String.format(Locale.ROOT, "%.1f%%", f.cardOtherShare() * 100.0)
                + " of transactions while overall growth remains positive; pairing working-capital credit with UPI QR promotion deepens digital margins.",
            String.format(Locale.ROOT,
                "Projected (model estimate, not guaranteed): ~₹%s/mo net acceptance & fee efficiency upside if card-heavy checkouts shift to UPI.",
                projectedGain.setScale(0, RoundingMode.HALF_UP)),
            projectedGain
        );
      }
      default -> new RecommendationPlan(
          "LOW",
          whySummary,
          "NO_ACTION_EXEMPT",
          "Maintain Current Zero-MDR UPI Acceptance (No Intervention Needed)",
          "Tribuo K-Means and Logistic Regression classify this workspace as healthy everyday digital acceptance with low failure/cancel friction and fast settlements.",
          "Projected impact: ₹0 change needed — preserve current frictionless Soundbox/UPI QR acceptance.",
          BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
      );
    };
  }

  private LedgerMetrics computeLedgerMetrics(List<Transaction> collections) {
    List<Transaction> successful = collections.stream()
        .filter(t -> "SUCCESS".equalsIgnoreCase(t.getStatus()))
        .toList();
    List<Transaction> upiSuccess = successful.stream().filter(this::isUpi).toList();

    LocalDate latestDate = collections.stream()
        .map(t -> t.getTransactionTime() != null ? t.getTransactionTime().toLocalDate() : LocalDate.now())
        .max(LocalDate::compareTo)
        .orElse(LocalDate.now());
    LocalDate window30Start = latestDate.minusDays(29);

    BigDecimal trailing30Upi = upiSuccess.stream()
        .filter(t -> t.getTransactionTime() != null && !t.getTransactionTime().toLocalDate().isBefore(window30Start))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    BigDecimal peakMonthUpi = upiSuccess.stream()
        .filter(t -> t.getTransactionTime() != null)
        .collect(Collectors.groupingBy(
            t -> YearMonth.from(t.getTransactionTime()),
            Collectors.reducing(BigDecimal.ZERO, Transaction::getAmount, BigDecimal::add)))
        .values().stream()
        .max(BigDecimal::compareTo)
        .orElse(BigDecimal.ZERO);

    BigDecimal monthlyUpiVolume = trailing30Upi.max(peakMonthUpi).setScale(2, RoundingMode.HALF_UP);
    boolean eligibleAbove1L = monthlyUpiVolume.compareTo(MONTHLY_ELIGIBILITY_THRESHOLD) >= 0;

    List<Transaction> largeUpiSuccess = upiSuccess.stream()
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .toList();

    long largeUpiCount = largeUpiSuccess.size();
    BigDecimal largeUpiVolume = largeUpiSuccess.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);

    List<Transaction> atRiskTx = collections.stream()
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .filter(t -> "FAILED".equalsIgnoreCase(t.getStatus())
            || (eligibleAbove1L && isUpi(t)))
        .toList();

    long atRiskCount = atRiskTx.size();
    BigDecimal atRiskVolume = atRiskTx.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);

    BigDecimal projectedMdr = eligibleAbove1L
        ? largeUpiVolume.multiply(SCENARIO_MDR_RATE).setScale(2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    return new LedgerMetrics(
        monthlyUpiVolume, eligibleAbove1L, largeUpiCount, largeUpiVolume,
        atRiskCount, atRiskVolume, projectedMdr);
  }

  private String buildApprovedOutcome(CopilotRecommendation rec) {
    String actionLabel = switch (rec.getRecommendedAction()) {
      case "UPI_EMI" -> "Simulated Activation: Zero-surcharge UPI / Credit EMI approved for checkouts above ₹2,000";
      case "WORKING_CAPITAL_CREDIT" -> "Simulated Activation: Merchant Working Capital Credit workflow approved";
      case "INSTANT_SETTLEMENT" -> "Simulated Activation: Priority Same-Day Instant Settlement approved";
      default -> "Approved: Zero-MDR UPI monitoring maintained (no change needed)";
    };
    return String.format(Locale.ROOT,
        "%s for workspace %s. Projected monthly retained volume: ₹%s (model estimate, not guaranteed) across %d elevated-risk orders. Actual measured impact: pending next post-approval transaction batch.",
        actionLabel,
        rec.getMerchantId(),
        rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP),
        rec.getAtRiskCount()
    );
  }

  private boolean isUpi(Transaction t) {
    return "UPI".equalsIgnoreCase(t.getPaymentMethod())
        || (t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).contains("UPI"));
  }

  private boolean isConsumerOutgoing(Transaction t) {
    if (t.getPaymentChannel() == null) {
      return false;
    }
    String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
    return ch.endsWith("_PAID") || ch.endsWith("_DEBIT");
  }

  private MerchantUser loadUser(String ownerSub) {
    return userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
  }

  private BigDecimal safeMoney(double value) {
    if (!Double.isFinite(value) || value < 0.0) {
      return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
  }

  private String truncate(String val, int maxLen) {
    if (val == null || val.length() <= maxLen) {
      return val;
    }
    return val.substring(0, maxLen);
  }

  private String toJson(Object value) {
    try {
      return objectMapper.writeValueAsString(value);
    } catch (Exception ex) {
      return "[]";
    }
  }

  private record LedgerMetrics(
      BigDecimal monthlyUpiVolume,
      boolean eligibleAbove1L,
      long largeUpiCount,
      BigDecimal largeUpiVolume,
      long atRiskCount,
      BigDecimal atRiskVolume,
      BigDecimal projectedMdrCost
  ) {
  }

  private record RecommendationPlan(
      String riskLevel,
      String whySummary,
      String recommendedAction,
      String actionTitle,
      String actionRationale,
      String benefitSummary,
      BigDecimal projectedRetainedMonthlyInr
  ) {
  }
}
