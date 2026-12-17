package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Persisted AI Copilot risk detection, explanation, single compliant action recommendation,
 * and explicit merchant approval outcome.
 */
@Entity
@Table(
    name = "copilot_recommendations",
    indexes = {
      @Index(name = "idx_copilot_merchant_created", columnList = "merchant_id,created_at")
    }
)
public class CopilotRecommendation {

  public static final String STATUS_PENDING = "PENDING_APPROVAL";
  public static final String STATUS_APPROVED = "APPROVED";
  public static final String STATUS_REJECTED = "REJECTED";
  public static final String STATUS_ACTIVATED = "ACTIVATED";
  public static final String STATUS_COMPLETED = "COMPLETED";
  public static final String STATUS_FAILED = "FAILED";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "merchant_id", nullable = false, length = 64)
  private String merchantId;

  @Column(name = "owner_sub", nullable = false, length = 128)
  private String ownerSub;

  @Column(name = "eligible_above_1l", nullable = false)
  private boolean eligibleAbove1L;

  @Column(name = "monthly_upi_volume", nullable = false, precision = 12, scale = 2)
  private BigDecimal monthlyUpiVolume;

  @Column(name = "large_upi_count", nullable = false)
  private long largeUpiCount;

  @Column(name = "large_upi_volume", nullable = false, precision = 12, scale = 2)
  private BigDecimal largeUpiVolume;

  @Column(name = "at_risk_count", nullable = false)
  private long atRiskCount;

  @Column(name = "at_risk_volume", nullable = false, precision = 12, scale = 2)
  private BigDecimal atRiskVolume;

  @Column(name = "projected_mdr_cost", nullable = false, precision = 12, scale = 2)
  private BigDecimal projectedMdrCost;

  @Column(name = "risk_level", nullable = false, length = 16)
  private String riskLevel;

  @Column(name = "why_explanation", nullable = false, columnDefinition = "TEXT")
  private String whyExplanation;

  @Column(name = "recommended_action", nullable = false, length = 40)
  private String recommendedAction;

  @Column(name = "action_title", nullable = false, length = 180)
  private String actionTitle;

  @Column(name = "action_rationale", nullable = false, columnDefinition = "TEXT")
  private String actionRationale;

  @Column(name = "merchant_benefit_summary", nullable = false, columnDefinition = "TEXT")
  private String merchantBenefitSummary;

  @Column(name = "projected_retained_monthly_inr", nullable = false, precision = 12, scale = 2)
  private BigDecimal projectedRetainedMonthlyInr;

  @Column(name = "compliance_notes", nullable = false, length = 400)
  private String complianceNotes;

  @Column(name = "model_used", nullable = false, length = 80)
  private String modelUsed;

  @Column(nullable = false, length = 24)
  private String status;

  @Column(name = "execution_outcome", columnDefinition = "TEXT")
  private String executionOutcome;

  @Column(name = "created_at", nullable = false)
  private LocalDateTime createdAt;

  @Column(name = "decided_at")
  private LocalDateTime decidedAt;

  @Column(name = "ml_segment", length = 64)
  private String mlSegment;

  @Column(name = "opportunity_type", length = 64)
  private String opportunityType;

  @Column(name = "anomaly_detected")
  private Boolean anomalyDetected;

  @Column(name = "anomaly_score")
  private Double anomalyScore;

  @Column(name = "confidence_score")
  private Double confidenceScore;

  @Column(name = "projected_30d_volume_inr", precision = 12, scale = 2)
  private BigDecimal projected30dVolumeInr;

  @Column(name = "forecast_lower_inr", precision = 12, scale = 2)
  private BigDecimal forecastLowerInr;

  @Column(name = "forecast_upper_inr", precision = 12, scale = 2)
  private BigDecimal forecastUpperInr;

  @Column(name = "actual_measured_impact_inr", precision = 12, scale = 2)
  private BigDecimal actualMeasuredImpactInr;

  @Column(name = "observed_facts_json", columnDefinition = "TEXT")
  private String observedFactsJson;

  @Column(name = "possible_explanations_json", columnDefinition = "TEXT")
  private String possibleExplanationsJson;

  @Column(name = "top_features_json", columnDefinition = "TEXT")
  private String topFeaturesJson;

  @Column(name = "model_version", length = 32)
  private String modelVersion;

  @Column(name = "analyzed_at")
  private LocalDateTime analyzedAt;

  public CopilotRecommendation() {
  }

  public CopilotRecommendation(
      String merchantId,
      String ownerSub,
      boolean eligibleAbove1L,
      BigDecimal monthlyUpiVolume,
      long largeUpiCount,
      BigDecimal largeUpiVolume,
      long atRiskCount,
      BigDecimal atRiskVolume,
      BigDecimal projectedMdrCost,
      String riskLevel,
      String whyExplanation,
      String recommendedAction,
      String actionTitle,
      String actionRationale,
      String merchantBenefitSummary,
      BigDecimal projectedRetainedMonthlyInr,
      String complianceNotes,
      String modelUsed,
      LocalDateTime createdAt) {
    this.merchantId = merchantId;
    this.ownerSub = ownerSub;
    this.eligibleAbove1L = eligibleAbove1L;
    this.monthlyUpiVolume = monthlyUpiVolume;
    this.largeUpiCount = largeUpiCount;
    this.largeUpiVolume = largeUpiVolume;
    this.atRiskCount = atRiskCount;
    this.atRiskVolume = atRiskVolume;
    this.projectedMdrCost = projectedMdrCost;
    this.riskLevel = riskLevel;
    this.whyExplanation = whyExplanation;
    this.recommendedAction = recommendedAction;
    this.actionTitle = actionTitle;
    this.actionRationale = actionRationale;
    this.merchantBenefitSummary = merchantBenefitSummary;
    this.projectedRetainedMonthlyInr = projectedRetainedMonthlyInr;
    this.complianceNotes = complianceNotes;
    this.modelUsed = modelUsed;
    this.status = STATUS_PENDING;
    this.createdAt = createdAt;
  }

  public void approve(String outcomeSummary, LocalDateTime timestamp) {
    this.status = STATUS_APPROVED;
    this.executionOutcome = outcomeSummary;
    this.decidedAt = timestamp;
  }

  public void reject(String outcomeSummary, LocalDateTime timestamp) {
    this.status = STATUS_REJECTED;
    this.executionOutcome = outcomeSummary;
    this.decidedAt = timestamp;
  }

  public void activateSimulated(String outcomeSummary) {
    this.status = STATUS_ACTIVATED;
    this.executionOutcome = outcomeSummary;
  }

  public void completeWithMeasuredImpact(BigDecimal actualImpactInr, String outcomeSummary) {
    this.status = STATUS_COMPLETED;
    this.actualMeasuredImpactInr = actualImpactInr;
    this.executionOutcome = outcomeSummary;
  }

  public void failActivation(String failureNote) {
    this.status = STATUS_FAILED;
    this.executionOutcome = failureNote;
  }

  public void enrichMlAnalysis(
      String mlSegment,
      String opportunityType,
      boolean anomalyDetected,
      double anomalyScore,
      double confidenceScore,
      BigDecimal projected30dVolumeInr,
      BigDecimal forecastLowerInr,
      BigDecimal forecastUpperInr,
      String observedFactsJson,
      String possibleExplanationsJson,
      String topFeaturesJson,
      String modelVersion,
      LocalDateTime analyzedAt) {
    this.mlSegment = mlSegment;
    this.opportunityType = opportunityType;
    this.anomalyDetected = anomalyDetected;
    this.anomalyScore = anomalyScore;
    this.confidenceScore = confidenceScore;
    this.projected30dVolumeInr = projected30dVolumeInr;
    this.forecastLowerInr = forecastLowerInr;
    this.forecastUpperInr = forecastUpperInr;
    this.observedFactsJson = observedFactsJson;
    this.possibleExplanationsJson = possibleExplanationsJson;
    this.topFeaturesJson = topFeaturesJson;
    this.modelVersion = modelVersion;
    this.analyzedAt = analyzedAt;
  }

  public Long getId() { return id; }
  public String getMerchantId() { return merchantId; }
  public String getOwnerSub() { return ownerSub; }
  public boolean isEligibleAbove1L() { return eligibleAbove1L; }
  public BigDecimal getMonthlyUpiVolume() { return monthlyUpiVolume; }
  public long getLargeUpiCount() { return largeUpiCount; }
  public BigDecimal getLargeUpiVolume() { return largeUpiVolume; }
  public long getAtRiskCount() { return atRiskCount; }
  public BigDecimal getAtRiskVolume() { return atRiskVolume; }
  public BigDecimal getProjectedMdrCost() { return projectedMdrCost; }
  public String getRiskLevel() { return riskLevel; }
  public String getWhyExplanation() { return whyExplanation; }
  public String getRecommendedAction() { return recommendedAction; }
  public String getActionTitle() { return actionTitle; }
  public String getActionRationale() { return actionRationale; }
  public String getMerchantBenefitSummary() { return merchantBenefitSummary; }
  public BigDecimal getProjectedRetainedMonthlyInr() { return projectedRetainedMonthlyInr; }
  public String getComplianceNotes() { return complianceNotes; }
  public String getModelUsed() { return modelUsed; }
  public String getStatus() { return status; }
  public String getExecutionOutcome() { return executionOutcome; }
  public LocalDateTime getCreatedAt() { return createdAt; }
  public LocalDateTime getDecidedAt() { return decidedAt; }
  public String getMlSegment() { return mlSegment; }
  public String getOpportunityType() { return opportunityType; }
  public boolean isAnomalyDetected() { return Boolean.TRUE.equals(anomalyDetected); }
  public double getAnomalyScore() { return anomalyScore != null ? anomalyScore : 0.0; }
  public double getConfidenceScore() { return confidenceScore != null ? confidenceScore : 0.0; }
  public BigDecimal getProjected30dVolumeInr() { return projected30dVolumeInr; }
  public BigDecimal getForecastLowerInr() { return forecastLowerInr; }
  public BigDecimal getForecastUpperInr() { return forecastUpperInr; }
  public BigDecimal getActualMeasuredImpactInr() { return actualMeasuredImpactInr; }
  public String getObservedFactsJson() { return observedFactsJson; }
  public String getPossibleExplanationsJson() { return possibleExplanationsJson; }
  public String getTopFeaturesJson() { return topFeaturesJson; }
  public String getModelVersion() { return modelVersion; }
  public LocalDateTime getAnalyzedAt() { return analyzedAt; }
}
