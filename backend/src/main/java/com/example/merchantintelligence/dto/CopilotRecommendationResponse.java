package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.model.CopilotRecommendation;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * API payload representing an AI Copilot risk detection, explanation, single recommended action,
 * and post-approval execution outcome.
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
    LocalDateTime decidedAt
) {
  public static final String MDR_SCENARIO_NOTE =
      "Projected MDR impact reflects an announced policy scenario (@0.30% on UPI > ₹2,000 for shops > ₹1,00,000/month; not yet live).";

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
        entity.getDecidedAt()
    );
  }
}
