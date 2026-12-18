package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.CopilotRecommendationResponse.EvidenceSnapshot;
import com.example.merchantintelligence.dto.CopilotStatusResponse;
import com.example.merchantintelligence.dto.DataQualityPanelResponse;
import com.example.merchantintelligence.dto.EvidenceItem;
import com.example.merchantintelligence.dto.LifecycleAuditResponse;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.LifecycleTransition;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.StructuredEvidence;
import com.example.merchantintelligence.dto.RecommendationEvidenceResponse;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.ModelManifest;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.RecommendationEvidence;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantIntelligenceEngine.IntelligenceBundle;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityNotFoundException;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

  private static final Logger log = LoggerFactory.getLogger(CopilotService.class);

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
  private final RecommendationLifecycleService lifecycleService;
  private final RecommendationEvidenceRepository evidenceRepo;
  private final EvidenceTraceabilityService evidenceTraceabilityService;
  private final AuthService authService;
  private final ImpactWorkflowService impactWorkflowService;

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

  public CopilotService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      CopilotRecommendationRepository recRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      MlModelRegistry mlModelRegistry,
      ObjectMapper objectMapper,
      MerchantIntelligenceEngine intelligenceEngine) {
    this(txRepo, userRepo, recRepo, consentService, featureExtractor,
        mlModelRegistry, objectMapper, intelligenceEngine, null, null, null, null, null);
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
      MerchantIntelligenceEngine intelligenceEngine,
      RecommendationLifecycleService lifecycleService,
      RecommendationEvidenceRepository evidenceRepo,
      EvidenceTraceabilityService evidenceTraceabilityService,
      AuthService authService,
      ImpactWorkflowService impactWorkflowService) {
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
    this.lifecycleService = lifecycleService;
    this.evidenceRepo = evidenceRepo;
    this.evidenceTraceabilityService = evidenceTraceabilityService;
    this.authService = authService;
    this.impactWorkflowService = impactWorkflowService;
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
    return recRepo.findByMerchantIdAndOwnerSubOrderByCreatedAtDesc(
            user.getActiveMerchantId(), ownerSub).stream()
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
    LocalDateTime now = LocalDateTime.now();
    String actorLabel = resolveActor(user, ownerSub);

    if (collections.isEmpty()) {
      return createInsufficientDataRecommendation(ownerSub, mid, user, actorLabel, now);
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

    String modelVersion = prediction.modelVersion();
    List<LifecycleTransition> initialHistory = List.of(
        new LifecycleTransition(
            null,
            CopilotRecommendation.STATUS_PENDING,
            now,
            actorLabel,
            "Generated by Tribuo v" + modelVersion + " + Phase 2 Decision Engine (" + plan.recommendationCategory() + ")"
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
        prediction.modelName() + " v" + modelVersion,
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
        truncate(modelVersion, 32),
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

    String supportingEvidence = plan.supportingEvidence() != null
        ? plan.supportingEvidence()
        : entity.getActionRationale();
    entity.enrichEvidenceTrace(supportingEvidence, ledger.largeUpiExposureInr());

    CopilotRecommendation saved = recRepo.save(entity);
    persistEvidenceBestEffort(
        saved, features, bundle, ledgerMetricValues(ledger), cashEvidence, now,
        modelVersion, supportingEvidence);
    lifecycleServiceSafe().recordInitial(
        saved, ownerSub, actorLabel,
        "Generated by Tribuo v" + modelVersion + " + Phase 2 Decision Engine ("
            + plan.recommendationCategory() + ")",
        now, modelVersion);
    return CopilotRecommendationResponse.from(saved);
  }

  /**
   * Zero-collection workspaces no longer return HTTP 400: an explicit, all-zero insufficient-data
   * recommendation is persisted so the merchant can see why analysis is unavailable.
   */
  private CopilotRecommendationResponse createInsufficientDataRecommendation(
      String ownerSub, String mid, MerchantUser user, String actorLabel, LocalDateTime now) {
    BigDecimal zero = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    String supportingEvidence =
        "Availability note: no merchant collection transactions are present in this workspace; "
            + "analysis is withheld and no product action is recommended. Upload a merchant CSV/PDF "
            + "statement to enable analysis.";
    StructuredEvidence structured = new StructuredEvidence(
        List.of("No merchant payment collection transactions are available in this workspace."),
        List.of(),
        List.of("Hypothesis: insufficient data prevents any reliable segment, risk or benefit inference."),
        List.of(),
        List.of(),
        List.of("No recommendation is made until a merchant statement with sufficient history is uploaded; any projection is not guaranteed and no causal claim is made.")
    );
    DataQualityReport dataQuality = new DataQualityReport(
        "INSUFFICIENT", "INSUFFICIENT_DATA", false, List.of(),
        List.of("No merchant collection transactions found in this workspace."));
    HistoricalSelfComparison comparisonBase = new HistoricalSelfComparison(
        false, "N/A", 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, "No baseline available.");
    RecommendationComparison comparison = new RecommendationComparison(
        "INSUFFICIENT_DATA",
        "No compliant action can be derived without uploaded collection transactions.",
        List.of()
    );

    CopilotRecommendation entity = new CopilotRecommendation(
        mid,
        ownerSub,
        false,
        zero,
        0,
        zero,
        0,
        zero,
        zero,
        "LOW",
        "Insufficient data: no merchant payment collection transactions found in this workspace.",
        "INSUFFICIENT_DATA",
        "Insufficient Data - analysis unavailable",
        "No compliant action can be derived without uploaded collection transactions.",
        "No projected benefit; upload a merchant statement to enable analysis.",
        zero,
        "RBI/NPCI compliant: no action recommended on insufficient data.",
        "PaytmMerchantGrowthCopilot-InsufficientData v1",
        now
    );
    entity.enrichEvidenceTrace(supportingEvidence, zero);
    entity.enrichPhase2Decision(
        "INSUFFICIENT_DATA",
        "INSUFFICIENT_DATA",
        "INSUFFICIENT",
        "Upload a merchant CSV/PDF statement with at least 5 collection transactions across 2 days.",
        "No action projected until sufficient data is available.",
        toJson(new EvidenceSnapshot(dataQuality, comparisonBase, structured)),
        toJson(comparison),
        actorLabel,
        toJson(List.of(new LifecycleTransition(
            null, CopilotRecommendation.STATUS_PENDING, now, actorLabel,
            "Generated insufficient-data placeholder; awaiting transaction upload.")))
    );

    CopilotRecommendation saved = recRepo.save(entity);
    IntelligenceBundle zeroBundle = new IntelligenceBundle(
        dataQuality, comparisonBase, structured, comparison, null);
    Map<String, String> metricValues = new LinkedHashMap<>();
    metricValues.put("monthlyUpiVolume", zero.toPlainString());
    metricValues.put("largeUpiExposureInr", zero.toPlainString());
    metricValues.put("failedHighTicketUpiCount", "0");
    persistEvidenceBestEffort(saved, featureExtractor.extract(List.of()), zeroBundle,
        metricValues, false, now, "1.0.0", supportingEvidence);
    lifecycleServiceSafe().recordInitial(
        saved, ownerSub, actorLabel,
        "Generated insufficient-data placeholder; awaiting transaction upload.", now, "1.0.0");
    return CopilotRecommendationResponse.from(saved);
  }

  private void persistEvidenceBestEffort(
      CopilotRecommendation saved,
      MerchantFeatures features,
      IntelligenceBundle bundle,
      Map<String, String> metricValues,
      boolean cashEvidence,
      LocalDateTime now,
      String modelVersion,
      String supportingEvidence) {
    if (evidenceRepo == null || evidenceTraceabilityService == null) {
      return;
    }
    try {
      List<EvidenceItem> items = evidenceTraceabilityService.trace(
          features, bundle.structuredEvidence(), metricValues);
      evidenceTraceabilityService.assertTraceable(bundle.structuredEvidence(), items);
      evidenceTraceabilityService.assertNoUnsupportedCashClaim(
          saved.getActionRationale() + " " + saved.getMerchantBenefitSummary(), cashEvidence);
      String traceJson = evidenceTraceabilityService.toJson(items);
      Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("structuredEvidence", bundle.structuredEvidence());
      snapshot.put("dataQuality", bundle.dataQuality());
      snapshot.put("historicalComparison", bundle.historicalComparison());
      snapshot.put("comparison", bundle.comparison());
      snapshot.put("supportingEvidence", supportingEvidence);
      String snapshotJson = objectMapper.writeValueAsString(snapshot);
      evidenceRepo.save(new RecommendationEvidence(
          saved.getId(), saved.getOwnerSub(), saved.getMerchantId(), modelVersion,
          saved.getReliabilityStatus(), saved.getDataQualityStatus(), traceJson, snapshotJson, now));
    } catch (Exception ex) {
      // Evidence is best-effort: an serialization/traceability failure must never break analysis.
      log.warn("Best-effort evidence persistence failed for recommendation {}: {}",
          saved.getId(), ex.getMessage());
    }
  }

  private Map<String, String> ledgerMetricValues(LedgerMetrics ledger) {
    Map<String, String> values = new LinkedHashMap<>();
    values.put("monthlyUpiVolume", ledger.monthlyUpiVolume().toPlainString());
    values.put("eligibleAbove1L", String.valueOf(ledger.eligibleAbove1L()));
    values.put("largeUpiCount", String.valueOf(ledger.largeUpiCount()));
    values.put("largeUpiExposureInr", ledger.largeUpiExposureInr().toPlainString());
    values.put("failedHighTicketUpiCount", String.valueOf(ledger.atRiskCount()));
    values.put("failedHighTicketUpiVolumeInr", ledger.atRiskVolume().toPlainString());
    values.put("projectedMdrCostInr", ledger.projectedMdrCost().toPlainString());
    return values;
  }

  // ---------------------------------------------------------------------------
  // Human-in-the-loop lifecycle: all transitions are delegated to the audited state machine.
  // ---------------------------------------------------------------------------

  public CopilotRecommendationResponse approveRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    String actor = resolveActor(user, ownerSub);
    String note = buildApprovedOutcome(rec);
    LocalDateTime now = LocalDateTime.now();
    lifecycleServiceSafe().transition(rec, DecisionThresholds.LifecycleTarget.APPROVE,
        ownerSub, actor, note, now, null, rec.getModelVersion());
    CopilotRecommendation saved = recRepo.save(rec);
    if (impactWorkflowService != null && saved.getId() != null) {
      impactWorkflowService.captureBaselineOnApproval(saved, ownerSub, now);
    }
    return CopilotRecommendationResponse.from(saved);
  }

  public CopilotRecommendationResponse activateRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    String actor = resolveActor(user, ownerSub);
    List<Transaction> postDecisionSuccess = findPostDecisionSuccessfulCollections(rec);
    LocalDateTime now = LocalDateTime.now();
    String note;
    BigDecimal measured = null;
    if (postDecisionSuccess.isEmpty()) {
      note = "Simulated Activation (Prototype): " + rec.getActionTitle()
          + " recorded as ACTIVATED in workspace " + rec.getMerchantId()
          + ". Projected impact: ₹" + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP)
          + "/mo (model estimate). Actual measured impact: awaiting new post-approval transaction upload.";
    } else {
      measured = sumAmounts(postDecisionSuccess);
      note = "Simulated Activation Completed: observed ₹" + measured
          + " across " + postDecisionSuccess.size()
          + " newly ingested successful transactions after approval (vs projected ₹"
          + rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP) + "/mo).";
    }

    lifecycleServiceSafe().transition(rec, DecisionThresholds.LifecycleTarget.ACTIVATE,
        ownerSub, actor, note, now, measured, rec.getModelVersion());
    CopilotRecommendation saved = recRepo.save(rec);
    if (impactWorkflowService != null && saved.getId() != null) {
      impactWorkflowService.markInterventionActivated(saved, ownerSub, now, note);
      if (CopilotRecommendation.STATUS_COMPLETED.equals(saved.getStatus())) {
        impactWorkflowService.markInterventionCompleted(saved, ownerSub, now, note);
      }
    }
    return CopilotRecommendationResponse.from(saved);
  }

  public CopilotRecommendationResponse completeRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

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

    LocalDateTime now = LocalDateTime.now();
    lifecycleServiceSafe().transition(rec, DecisionThresholds.LifecycleTarget.COMPLETE,
        ownerSub, actor, summary, now, measured, rec.getModelVersion());
    CopilotRecommendation saved = recRepo.save(rec);
    if (impactWorkflowService != null && saved.getId() != null) {
      impactWorkflowService.markInterventionCompleted(saved, ownerSub, now, summary);
    }
    return CopilotRecommendationResponse.from(saved);
  }

  public CopilotRecommendationResponse rejectRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    String actor = resolveActor(user, ownerSub);
    String note = "Declined by merchant. No Paytm product or simulated workflow was activated.";
    lifecycleServiceSafe().transition(rec, DecisionThresholds.LifecycleTarget.REJECT,
        ownerSub, actor, note, LocalDateTime.now(), null, rec.getModelVersion());
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  private RecommendationLifecycleService lifecycleServiceSafe() {
    return lifecycleService != null ? lifecycleService : new RecommendationLifecycleService();
  }

  // ---------------------------------------------------------------------------
  // Additional read-only explainability APIs used by CopilotInsightsController.
  // ---------------------------------------------------------------------------

  public DataQualityPanelResponse getDataQualityPanel(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = loadUser(ownerSub);
    CopilotStatusResponse status = getStatus(ownerSub);

    List<String> limitations = List.of();
    List<CopilotRecommendation> recs = recRepo.findByMerchantIdAndOwnerSubOrderByCreatedAtDesc(
        user.getActiveMerchantId(), ownerSub);
    if (!recs.isEmpty()) {
      StructuredEvidence evidence = latestStructuredEvidence(recs.get(0));
      if (evidence != null && evidence.limitationsAndUncertainty() != null) {
        limitations = evidence.limitationsAndUncertainty();
      }
    }

    boolean analysisAllowed = status.dataQuality() != null && !blocksAnalysis(status.dataQuality());
    return new DataQualityPanelResponse(
        status.dataQuality(),
        status.historicalComparison(),
        limitations,
        analysisAllowed,
        decisionThresholds()
    );
  }

  public RecommendationComparison getComparison(String ownerSub, Long id) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = ownedRecommendation(ownerSub, id);
    RecommendationComparison parsed = parseObject(
        rec.getComparisonAlternativesJson(), RecommendationComparison.class);
    if (parsed != null) {
      return parsed;
    }
    return new RecommendationComparison(
        rec.getRecommendationCategory() != null
            ? rec.getRecommendationCategory()
            : rec.getRecommendedAction(),
        "No alternative comparison is available for this recommendation.",
        List.of()
    );
  }

  public RecommendationEvidenceResponse getEvidence(String ownerSub, Long id) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = ownedRecommendation(ownerSub, id);
    RecommendationEvidence evidence = evidenceRepo != null
        ? evidenceRepo.findByRecommendationIdAndOwnerSub(id, ownerSub).orElse(null)
        : null;

    List<EvidenceItem> items = List.of();
    String snapshotJson;
    LocalDateTime capturedAt;
    if (evidence != null) {
      try {
        if (evidence.getTraceJson() != null && !evidence.getTraceJson().isBlank()) {
          List<EvidenceItem> parsed = objectMapper.readValue(
              evidence.getTraceJson(), new TypeReference<>() {});
          if (parsed != null) {
            items = parsed;
          }
        }
      } catch (Exception ignored) {
        items = List.of();
      }
      snapshotJson = evidence.getSnapshotJson() != null ? evidence.getSnapshotJson() : "{}";
      capturedAt = evidence.getCapturedAt() != null ? evidence.getCapturedAt() : rec.getCreatedAt();
    } else {
      // Legacy rows have no immutable snapshot: expose the stored evidence JSON instead.
      snapshotJson = rec.getStructuredEvidenceJson() != null
          ? rec.getStructuredEvidenceJson() : "{}";
      capturedAt = rec.getCreatedAt();
    }
    return new RecommendationEvidenceResponse(
        id,
        rec.getMerchantId(),
        rec.getOwnerSub(),
        rec.getRecommendationCategory(),
        evidence != null ? evidence.getModelVersion() : rec.getModelVersion(),
        evidence != null ? evidence.getReliabilityStatus() : rec.getReliabilityStatus(),
        evidence != null ? evidence.getDataQualityStatus() : rec.getDataQualityStatus(),
        items,
        snapshotJson,
        capturedAt
    );
  }

  public List<LifecycleAuditResponse> getAudit(String ownerSub, Long id) {
    consentService.requireActiveConsent(ownerSub);
    ownedRecommendation(ownerSub, id);
    return lifecycleServiceSafe().auditsFor(id, ownerSub).stream()
        .map(CopilotService::mapAudit)
        .toList();
  }

  public static LifecycleAuditResponse mapAudit(LifecycleAudit audit) {
    return new LifecycleAuditResponse(
        audit.getId(),
        audit.getRecommendationId(),
        audit.getOwnerSub(),
        audit.getFromStatus(),
        audit.getToStatus(),
        audit.getOccurredAt(),
        audit.getActor(),
        audit.getNote(),
        audit.getModelVersion()
    );
  }

  private CopilotRecommendation ownedRecommendation(String ownerSub, Long id) {
    CopilotRecommendation rec = recRepo.findById(id)
        .orElseThrow(() -> new EntityNotFoundException("Recommendation " + id + " not found."));
    if (!ownerSub.equals(rec.getOwnerSub())) {
      throw new AccessDeniedException("Recommendation not owned by signed-in merchant.");
    }
    return rec;
  }

  private boolean blocksAnalysis(DataQualityReport dataQuality) {
    String quality = dataQuality.dataQualityStatus() == null
        ? "" : dataQuality.dataQualityStatus().toUpperCase(Locale.ROOT);
    String reliability = dataQuality.modelReliability() == null
        ? "" : dataQuality.modelReliability().toUpperCase(Locale.ROOT);
    return quality.contains("INSUFFICIENT")
        || reliability.contains("INSUFFICIENT_DATA")
        || reliability.contains("UNSUPPORTED_PROFILE");
  }

  private StructuredEvidence latestStructuredEvidence(CopilotRecommendation rec) {
    String json = rec.getStructuredEvidenceJson();
    if (json == null || json.isBlank()) {
      return null;
    }
    EvidenceSnapshot snapshot = parseObject(json, EvidenceSnapshot.class);
    if (snapshot != null && snapshot.structuredEvidence() != null) {
      return snapshot.structuredEvidence();
    }
    return parseObject(json, StructuredEvidence.class);
  }

  private Map<String, Object> decisionThresholds() {
    Map<String, Object> thresholds = new LinkedHashMap<>();
    thresholds.put("minTxnsForInference", DecisionThresholds.MIN_TXNS_FOR_INFERENCE);
    thresholds.put("minDaysForInference", DecisionThresholds.MIN_DAYS_FOR_INFERENCE);
    thresholds.put("healthyMinTxns", DecisionThresholds.HEALTHY_MIN_TXNS);
    thresholds.put("healthyMinDays", DecisionThresholds.HEALTHY_MIN_DAYS);
    thresholds.put("creditMinDays", DecisionThresholds.CREDIT_MIN_DAYS);
    thresholds.put("creditMinTxns", DecisionThresholds.CREDIT_MIN_TXNS);
    thresholds.put("creditMaxFailShare", DecisionThresholds.CREDIT_MAX_FAIL_SHARE);
    thresholds.put("creditMinMonthlyInr", DecisionThresholds.CREDIT_MIN_MONTHLY_INR);
    thresholds.put("stableMaxFailShare", DecisionThresholds.STABLE_MAX_FAIL_SHARE);
    thresholds.put("stableMaxHtFailShare", DecisionThresholds.STABLE_MAX_HT_FAIL_SHARE);
    thresholds.put("settlementPendingMinInr", DecisionThresholds.SETTLEMENT_PENDING_MIN_INR);
    thresholds.put("settlementDelayMinHours", DecisionThresholds.SETTLEMENT_DELAY_MIN_HOURS);
    thresholds.put("highTicketInr", DecisionThresholds.HIGH_TICKET_INR);
    thresholds.put("eligibilityMonthlyMinInr", DecisionThresholds.ELIGIBILITY_MONTHLY_MIN_INR);
    thresholds.put("mdrScenarioRate", DecisionThresholds.MDR_SCENARIO_RATE);
    thresholds.put("allowedTransitions", DecisionThresholds.ALLOWED_TRANSITIONS);
    return thresholds;
  }

  private <T> T parseObject(String json, Class<T> cls) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return objectMapper.readValue(json, cls);
    } catch (Exception ex) {
      return null;
    }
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
    if (authService != null) {
      try {
        String email = authService.getProfile(ownerSub).email();
        if (email != null && !email.isBlank()) {
          return email.trim();
        }
      } catch (Exception ignored) {
        // Fall back to the locally loaded merchant profile.
      }
    }
    if (user != null && user.getEmail() != null && !user.getEmail().isBlank()) {
      return user.getEmail().trim();
    }
    return ownerSub;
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

    BigDecimal monthlyUpiVolume = trailing30Upi.setScale(2, RoundingMode.HALF_UP);
    boolean eligibleAbove1L = monthlyUpiVolume.compareTo(MONTHLY_ELIGIBILITY_THRESHOLD) >= 0;

    // Successful large UPI tickets are exposure only, never recoverable / at-risk volume.
    BigDecimal largeUpiExposureInr = upiSuccess.stream()
        .filter(t -> t.getTransactionTime() != null
            && !t.getTransactionTime().toLocalDate().isBefore(window30Start)
            && !t.getTransactionTime().toLocalDate().isAfter(latestDate))
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);
    long largeUpiCount = upiSuccess.stream()
        .filter(t -> t.getTransactionTime() != null
            && !t.getTransactionTime().toLocalDate().isBefore(window30Start)
            && !t.getTransactionTime().toLocalDate().isAfter(latestDate))
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .count();

    // At-risk is strictly FAILED high-ticket UPI, not successful exposure.
    List<Transaction> atRiskTx = collections.stream()
        .filter(t -> t.getTransactionTime() != null
            && !t.getTransactionTime().toLocalDate().isBefore(window30Start)
            && !t.getTransactionTime().toLocalDate().isAfter(latestDate))
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .filter(t -> "FAILED".equalsIgnoreCase(t.getStatus()) && isUpi(t))
        .toList();
    long atRiskCount = atRiskTx.size();
    BigDecimal atRiskVolume = atRiskTx.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);

    BigDecimal projectedMdr = eligibleAbove1L
        ? largeUpiExposureInr.multiply(SCENARIO_MDR_RATE).setScale(2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    return new LedgerMetrics(
        monthlyUpiVolume,
        eligibleAbove1L,
        largeUpiCount,
        largeUpiExposureInr,
        largeUpiExposureInr,
        atRiskCount,
        atRiskVolume,
        projectedMdr
    );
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
      BigDecimal largeUpiExposureInr,
      long atRiskCount,
      BigDecimal atRiskVolume,
      BigDecimal projectedMdrCost
  ) {
  }
}
