package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.CopilotRecommendationResponse.EvidenceSnapshot;
import com.example.merchantintelligence.dto.CopilotStatusResponse;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.LifecycleTransition;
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
import com.example.merchantintelligence.service.MerchantIntelligenceEngine.IntelligenceBundle;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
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
import org.springframework.beans.factory.annotation.Autowired;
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
  private final MerchantIntelligenceEngine intelligenceEngine;

  public CopilotService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      CopilotRecommendationRepository recRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry,
      ObjectMapper objectMapper) {
    this(txRepo, userRepo, recRepo, consentService, featureExtractor,
        mlModelRegistry, objectMapper, new MerchantIntelligenceEngine());
  }

  @Autowired
  public CopilotService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      CopilotRecommendationRepository recRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry,
      ObjectMapper objectMapper,
      MerchantIntelligenceEngine intelligenceEngine) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.recRepo = recRepo;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor;
    this.mlModelRegistry = mlModelRegistry;
    this.objectMapper = (objectMapper != null ? objectMapper : new ObjectMapper())
        .copy()
        .findAndRegisterModules()
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    this.intelligenceEngine = intelligenceEngine != null ? intelligenceEngine : new MerchantIntelligenceEngine();
  }

  public CopilotStatusResponse getStatus(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String mid = user.getActiveMerchantId();
    List<Transaction> all = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    List<Transaction> collections = all.stream().filter(t -> !isConsumerOutgoing(t)).toList();
    boolean ready = mlModelRegistry.isReady();
    ModelManifest manifest = mlModelRegistry.getManifest().orElse(null);

    DataQualityReport dataQuality = null;
    HistoricalSelfComparison historicalComparison = null;
    if (!collections.isEmpty()) {
      MerchantFeatures features = featureExtractor.extract(collections);
      boolean cashEvidence = hasCashEvidence(collections);
      MlPrediction previewPred = null;
      if (ready) {
        try {
          previewPred = mlModelRegistry.predict(features);
        } catch (Exception ignored) {
          previewPred = null;
        }
      }
      dataQuality = intelligenceEngine.assessDataQuality(features, previewPred, cashEvidence);
      historicalComparison = intelligenceEngine.computeHistoricalComparison(features);
    }

    return new CopilotStatusResponse(
        consentService.hasActiveConsent(ownerSub),
        ready,
        manifest != null ? manifest.modelName() : "NONE",
        all.size(),
        collections.size(),
        mlModelRegistry.getStatus().name(),
        manifest != null ? manifest.modelVersion() : "NONE",
        manifest != null ? manifest.datasetOrigin() : "NONE",
        mlModelRegistry.getLastError(),
        dataQuality,
        historicalComparison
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
    boolean cashEvidence = hasCashEvidence(collections);

    IntelligenceBundle bundle = intelligenceEngine.analyze(
        features,
        prediction,
        ledger.eligibleAbove1L(),
        ledger.monthlyUpiVolume(),
        ledger.largeUpiCount(),
        ledger.largeUpiVolume(),
        ledger.atRiskCount(),
        ledger.atRiskVolume(),
        ledger.projectedMdrCost(),
        cashEvidence
    );

    var plan = bundle.selected();
    var structured = bundle.structuredEvidence();

    ComplianceGuardrail.assertCompliant(
        plan.recommendedAction(),
        plan.whySummary(),
        plan.actionTitle(),
        plan.actionRationale(),
        plan.benefitSummary()
    );

    LocalDateTime now = LocalDateTime.now();
    String actorLabel = resolveActor(user, ownerSub);
    List<LifecycleTransition> initialHistory = List.of(
        new LifecycleTransition(
            null,
            CopilotRecommendation.STATUS_PENDING,
            now,
            actorLabel,
            "Generated by Tribuo v" + prediction.modelVersion() + " + Phase 2 Decision Engine (" + plan.recommendationCategory() + ")"
        )
    );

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
        truncate(plan.actionTitle(), 180),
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
        toJson(structured.observedFacts()),
        toJson(structured.possibleExplanations()),
        toJson(prediction.topZScoreDrivers()),
        truncate(prediction.modelVersion(), 32),
        now
    );

    entity.enrichPhase2Decision(
        truncate(plan.recommendationCategory(), 64),
        truncate(bundle.dataQuality().modelReliability(), 32),
        truncate(bundle.dataQuality().dataQualityStatus(), 32),
        plan.eligibilityRequirements(),
        plan.possibleTradeOffs(),
        toJson(new EvidenceSnapshot(bundle.dataQuality(), bundle.historicalComparison(), structured)),
        toJson(bundle.comparison()),
        actorLabel,
        toJson(initialHistory)
    );

    return CopilotRecommendationResponse.from(recRepo.save(entity));
  }

  public CopilotRecommendationResponse approveRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Invalid lifecycle transition: expected PENDING_APPROVAL, current status is " + rec.getStatus() + ".");
    }

    LocalDateTime now = LocalDateTime.now();
    String actor = resolveActor(user, ownerSub);
    String outcome = buildApprovedOutcome(rec);
    String historyJson = appendTransition(
        rec, CopilotRecommendation.STATUS_PENDING, CopilotRecommendation.STATUS_APPROVED, now, actor,
        "Merchant approved recommended action.");
    rec.approve(outcome, now, actor, historyJson);
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse activateRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_APPROVED.equals(rec.getStatus())) {
      throw new IllegalStateException("Invalid lifecycle transition: recommendation must be APPROVED before activation (current: " + rec.getStatus() + ").");
    }

    LocalDateTime now = LocalDateTime.now();
    String actor = resolveActor(user, ownerSub);
    List<Transaction> postDecisionSuccess = findPostDecisionSuccessfulCollections(rec);

    if (postDecisionSuccess.isEmpty()) {
      String historyJson = appendTransition(
          rec, CopilotRecommendation.STATUS_APPROVED, CopilotRecommendation.STATUS_ACTIVATED, now, actor,
          "Simulated activation recorded; awaiting post-approval transaction batch.");
      rec.activateSimulated(
          "Simulated Activation (Prototype): " + rec.getActionTitle()
              + " recorded as ACTIVATED in workspace " + rec.getMerchantId()
              + ". Projected impact: ₹" + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP)
              + "/mo (model estimate). Actual measured impact: awaiting new post-approval transaction upload.",
          now,
          actor,
          historyJson
      );
    } else {
      BigDecimal measured = sumAmounts(postDecisionSuccess);
      String historyStep1 = appendTransitionJson(
          rec.getTransitionHistoryJson(), rec, CopilotRecommendation.STATUS_APPROVED, CopilotRecommendation.STATUS_ACTIVATED, now, actor,
          "Simulated activation triggered with post-approval transactions available.");
      String historyStep2 = appendTransitionJson(
          historyStep1, rec, CopilotRecommendation.STATUS_ACTIVATED, CopilotRecommendation.STATUS_COMPLETED, now, actor,
          "Measured ₹" + measured + " across " + postDecisionSuccess.size() + " post-approval transaction(s).");
      rec.completeWithMeasuredImpact(
          measured,
          "Simulated Activation Completed: observed ₹" + measured
              + " across " + postDecisionSuccess.size()
              + " newly ingested successful transactions after approval (vs projected ₹"
              + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP) + "/mo).",
          now,
          actor,
          historyStep2
      );
    }

    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse completeRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_ACTIVATED.equals(rec.getStatus())) {
      throw new IllegalStateException("Invalid lifecycle transition: recommendation must be ACTIVATED before completion (current: " + rec.getStatus() + ").");
    }

    LocalDateTime now = LocalDateTime.now();
    String actor = resolveActor(user, ownerSub);
    List<Transaction> postDecisionSuccess = findPostDecisionSuccessfulCollections(rec);
    BigDecimal measured = postDecisionSuccess.isEmpty()
        ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
        : sumAmounts(postDecisionSuccess);
    String summary = postDecisionSuccess.isEmpty()
        ? "Completed by merchant: no post-approval transaction batch uploaded yet (measured impact ₹0.00 recorded)."
        : "Lifecycle Completed: measured ₹" + measured + " across " + postDecisionSuccess.size()
            + " post-approval successful transactions (vs projected ₹"
            + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP) + "/mo).";
    String historyJson = appendTransition(
        rec, CopilotRecommendation.STATUS_ACTIVATED, CopilotRecommendation.STATUS_COMPLETED, now, actor, summary);
    rec.completeWithMeasuredImpact(measured, summary, now, actor, historyJson);
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse rejectRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Invalid lifecycle transition: cannot reject recommendation in status " + rec.getStatus() + ".");
    }

    LocalDateTime now = LocalDateTime.now();
    String actor = resolveActor(user, ownerSub);
    String historyJson = appendTransition(
        rec, CopilotRecommendation.STATUS_PENDING, CopilotRecommendation.STATUS_REJECTED, now, actor,
        "Merchant declined recommendation; zero workflow activated.");
    rec.reject("Declined by merchant. No Paytm product or simulated workflow was activated.", now, actor, historyJson);
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  private List<Transaction> findPostDecisionSuccessfulCollections(CopilotRecommendation rec) {
    LocalDateTime cutoff = rec.getApprovedAt() != null
        ? rec.getApprovedAt()
        : (rec.getDecidedAt() != null ? rec.getDecidedAt() : rec.getCreatedAt());
    return txRepo.findByMerchantIdOrderByTransactionTimeDesc(rec.getMerchantId()).stream()
        .filter(t -> !isConsumerOutgoing(t))
        .filter(t -> "SUCCESS".equalsIgnoreCase(t.getStatus()))
        .filter(t -> t.getTransactionTime() != null && t.getTransactionTime().isAfter(cutoff))
        .toList();
  }

  private BigDecimal sumAmounts(List<Transaction> txs) {
    return txs.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);
  }

  private boolean hasCashEvidence(List<Transaction> collections) {
    return collections.stream().anyMatch(t -> {
      String m = t.getPaymentMethod() != null ? t.getPaymentMethod().toUpperCase(Locale.ROOT) : "";
      String c = t.getPaymentChannel() != null ? t.getPaymentChannel().toUpperCase(Locale.ROOT) : "";
      return m.contains("CASH") || c.contains("CASH");
    });
  }

  private String resolveActor(MerchantUser user, String ownerSub) {
    if (user != null && user.getEmail() != null && !user.getEmail().isBlank()) {
      return user.getEmail().trim();
    }
    return ownerSub;
  }

  private String appendTransition(
      CopilotRecommendation rec,
      String fromStatus,
      String toStatus,
      LocalDateTime timestamp,
      String actor,
      String note) {
    return appendTransitionJson(
        rec.getTransitionHistoryJson(), rec, fromStatus, toStatus, timestamp, actor, note);
  }

  private String appendTransitionJson(
      String existingJson,
      CopilotRecommendation rec,
      String fromStatus,
      String toStatus,
      LocalDateTime timestamp,
      String actor,
      String note) {
    List<LifecycleTransition> list = new ArrayList<>();
    if (existingJson != null && !existingJson.isBlank()) {
      try {
        list.addAll(objectMapper.readValue(existingJson, new TypeReference<>() {}));
      } catch (Exception ignored) {
      }
    } else if (rec.getCreatedAt() != null) {
      list.add(new LifecycleTransition(
          null, CopilotRecommendation.STATUS_PENDING, rec.getCreatedAt(), rec.getOwnerSub(), "Initial recommendation created."));
    }
    list.add(new LifecycleTransition(fromStatus, toStatus, timestamp, actor, note));
    return toJson(list);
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
}
