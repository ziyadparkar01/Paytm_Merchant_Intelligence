package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.LifecycleTransition;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationComparison;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.StructuredEvidence;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * API payload representing an ML-detected merchant growth opportunity, 6-part structured
 * evidence, eligibility & multi-option comparison, AI transparency metadata, and immutable
 * timestamped lifecycle history.
 */
public record CopilotRecommendationResponse(
    Long id,
    String merchantId,
    boolean eligibleAbove1L,
    BigDecimal monthlyUpiVolume,
    long largeUpiCount,
    BigDecimal largeUpiVolume,
    long atRiskCount,
    BigDecimal atRiskVolume,
    BigDecimal projectedMdrCost,
    String scenarioNote,
    String riskLevel,
    String whyExplanation,
    String recommendedAction,
    String actionTitle,
    String actionRationale,
    String merchantBenefitSummary,
    BigDecimal projectedRetainedMonthlyInr,
    String complianceNotes,
    String modelUsed,
    String status,
    String executionOutcome,
    LocalDateTime createdAt,
    LocalDateTime decidedAt,
    String mlSegment,
    String opportunityType,
    boolean anomalyDetected,
    double anomalyScore,
    double confidenceScore,
    BigDecimal projected30dVolumeInr,
    BigDecimal forecastLowerInr,
    BigDecimal forecastUpperInr,
    BigDecimal actualMeasuredImpactInr,
    List<String> observedFacts,
    List<String> possibleExplanations,
    Map<String, Double> topFeatures,
    String modelVersion,
    LocalDateTime analyzedAt,
    String simulationNotice,
    String recommendationCategory,
    String reliabilityStatus,
    String dataQualityStatus,
    String eligibilityRequirements,
    String possibleTradeOffs,
    DataQualityReport dataQuality,
    HistoricalSelfComparison historicalComparison,
    StructuredEvidence structuredEvidence,
    RecommendationComparison comparison,
    LocalDateTime approvedAt,
    LocalDateTime rejectedAt,
    LocalDateTime activatedAt,
    LocalDateTime completedAt,
    String lastActionBy,
    List<LifecycleTransition> transitionHistory,
    String supportingEvidence,
    BigDecimal largeUpiExposureInr
) {

  public record EvidenceSnapshot(
      DataQualityReport dataQuality,
      HistoricalSelfComparison historicalComparison,
      StructuredEvidence structuredEvidence
  ) {
  }

  public static final String MDR_SCENARIO_NOTE =
      "Projected MDR impact reflects an announced policy scenario (@0.30% on UPI > ₹2,000 for merchants > ₹1,00,000/month; modeled estimate, not guaranteed).";

  public static final String PROTOTYPE_SIMULATION_NOTICE =
      "Approving or activating an action records your decision in the database and simulates enablement in this prototype; no live Paytm MID API is called.";

  private static final ObjectMapper JSON_MAPPER = new ObjectMapper()
      .findAndRegisterModules()
      .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  public static CopilotRecommendationResponse from(CopilotRecommendation entity) {
    EvidenceSnapshot snap = parseObject(entity.getStructuredEvidenceJson(), EvidenceSnapshot.class);
    RecommendationComparison comparison = parseObject(
        entity.getComparisonAlternativesJson(), RecommendationComparison.class);
    List<LifecycleTransition> history = parseTransitions(entity.getTransitionHistoryJson());

    String resolvedCategory = entity.getRecommendationCategory() != null
        ? entity.getRecommendationCategory()
        : (entity.getOpportunityType() != null ? entity.getOpportunityType() : entity.getRecommendedAction());
    String resolvedReliability = entity.getReliabilityStatus() != null
        ? entity.getReliabilityStatus()
        : "VALID";
    String resolvedQuality = entity.getDataQualityStatus() != null
        ? entity.getDataQualityStatus()
        : "GOOD";

    return new CopilotRecommendationResponse(
        entity.getId(),
        entity.getMerchantId(),
        entity.isEligibleAbove1L(),
        entity.getMonthlyUpiVolume(),
        entity.getLargeUpiCount(),
        entity.getLargeUpiVolume(),
        entity.getAtRiskCount(),
        entity.getAtRiskVolume(),
        entity.getProjectedMdrCost(),
        MDR_SCENARIO_NOTE,
        entity.getRiskLevel(),
        entity.getWhyExplanation(),
        entity.getRecommendedAction(),
        entity.getActionTitle(),
        entity.getActionRationale(),
        entity.getMerchantBenefitSummary(),
        entity.getProjectedRetainedMonthlyInr(),
        entity.getComplianceNotes(),
        entity.getModelUsed(),
        entity.getStatus(),
        entity.getExecutionOutcome(),
        entity.getCreatedAt(),
        entity.getDecidedAt(),
        entity.getMlSegment(),
        entity.getOpportunityType(),
        entity.isAnomalyDetected(),
        entity.getAnomalyScore(),
        entity.getConfidenceScore(),
        entity.getProjected30dVolumeInr(),
        entity.getForecastLowerInr(),
        entity.getForecastUpperInr(),
        entity.getActualMeasuredImpactInr(),
        parseStringList(entity.getObservedFactsJson()),
        parseStringList(entity.getPossibleExplanationsJson()),
        parseDoubleMap(entity.getTopFeaturesJson()),
        entity.getModelVersion() != null ? entity.getModelVersion() : "1.0.0",
        entity.getAnalyzedAt() != null ? entity.getAnalyzedAt() : entity.getCreatedAt(),
        PROTOTYPE_SIMULATION_NOTICE,
        resolvedCategory,
        resolvedReliability,
        resolvedQuality,
        entity.getEligibilityRequirements(),
        entity.getPossibleTradeOffs(),
        snap != null ? snap.dataQuality() : null,
        snap != null ? snap.historicalComparison() : null,
        snap != null ? snap.structuredEvidence() : null,
        comparison,
        entity.getApprovedAt(),
        entity.getRejectedAt(),
        entity.getActivatedAt(),
        entity.getCompletedAt(),
        entity.getLastActionBy(),
        history,
        entity.getSupportingEvidence() != null ? entity.getSupportingEvidence() : entity.getActionRationale(),
        entity.getLargeUpiExposureInr() != null ? entity.getLargeUpiExposureInr() : BigDecimal.ZERO
    );
  }

  private static <T> T parseObject(String json, Class<T> cls) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return JSON_MAPPER.readValue(json, cls);
    } catch (Exception ex) {
      return null;
    }
  }

  private static List<LifecycleTransition> parseTransitions(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return JSON_MAPPER.readValue(json, new TypeReference<>() {});
    } catch (Exception ex) {
      return List.of();
    }
  }

  private static List<String> parseStringList(String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      return JSON_MAPPER.readValue(json, new TypeReference<>() {});
    } catch (Exception ex) {
      return List.of();
    }
  }

  private static Map<String, Double> parseDoubleMap(String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      return JSON_MAPPER.readValue(json, new TypeReference<>() {});
    } catch (Exception ex) {
      return Map.of();
    }
  }
}
