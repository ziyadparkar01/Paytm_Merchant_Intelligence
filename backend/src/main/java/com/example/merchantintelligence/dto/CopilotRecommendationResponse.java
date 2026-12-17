package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.model.CopilotRecommendation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * API payload representing an ML-detected merchant growth opportunity, observed-vs-hypothesized
 * explanation, single compliant recommended action, AI transparency metadata, and projected vs actual outcome.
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
    String simulationNotice
) {

  public static final String MDR_SCENARIO_NOTE =
      "Projected MDR impact reflects an announced policy scenario (@0.30% on UPI > ₹2,000 for merchants > ₹1,00,000/month; modeled estimate, not guaranteed).";

  public static final String PROTOTYPE_SIMULATION_NOTICE =
      "Approving or activating an action records your decision in the database and simulates enablement in this prototype; no live Paytm MID API is called.";

  private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

  public static CopilotRecommendationResponse from(CopilotRecommendation entity) {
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
        PROTOTYPE_SIMULATION_NOTICE
    );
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
