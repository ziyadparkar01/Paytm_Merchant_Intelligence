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

  @Column(name = "recommendation_category", length = 64)
  private String recommendationCategory;

  @Column(name = "reliability_status", length = 32)
  private String reliabilityStatus;

  @Column(name = "data_quality_status", length = 32)
  private String dataQualityStatus;

  @Column(name = "eligibility_requirements", columnDefinition = "TEXT")
  private String eligibilityRequirements;

  @Column(name = "possible_trade_offs", columnDefinition = "TEXT")
  private String possibleTradeOffs;

  @Column(name = "structured_evidence_json", columnDefinition = "TEXT")
  private String structuredEvidenceJson;

  @Column(name = "comparison_alternatives_json", columnDefinition = "TEXT")
  private String comparisonAlternativesJson;

  @Column(name = "approved_at")
  private LocalDateTime approvedAt;

  @Column(name = "rejected_at")
  private LocalDateTime rejectedAt;

  @Column(name = "activated_at")
  private LocalDateTime activatedAt;

  @Column(name = "completed_at")
  private LocalDateTime completedAt;

  @Column(name = "last_action_by", length = 128)
  private String lastActionBy;

  @Column(name = "transition_history_json", columnDefinition = "TEXT")
  private String transitionHistoryJson;

  @Column(name = "supporting_evidence", columnDefinition = "TEXT")
  private String supportingEvidence;

  @Column(name = "large_upi_exposure_inr", precision = 12, scale = 2)
  private BigDecimal largeUpiExposureInr;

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
    this.largeUpiExposureInr = BigDecimal.ZERO;
  }

  public void approve(String outcomeSummary, LocalDateTime timestamp) {
    approve(outcomeSummary, timestamp, null, null);
  }

  public void approve(String outcomeSummary, LocalDateTime timestamp, String actor, String updatedHistoryJson) {
    if (!STATUS_PENDING.equals(this.status)) {
      throw new IllegalStateException("Cannot approve recommendation from status " + this.status + ".");
    }
    this.status = STATUS_APPROVED;
    this.executionOutcome = outcomeSummary;
    this.decidedAt = timestamp;
    this.approvedAt = timestamp;
    if (actor != null) this.lastActionBy = actor;
    if (updatedHistoryJson != null) this.transitionHistoryJson = updatedHistoryJson;
  }

  public void reject(String outcomeSummary, LocalDateTime timestamp) {
    reject(outcomeSummary, timestamp, null, null);
  }

  public void reject(String outcomeSummary, LocalDateTime timestamp, String actor, String updatedHistoryJson) {
    if (!STATUS_PENDING.equals(this.status)) {
      throw new IllegalStateException("Cannot reject recommendation from status " + this.status + ".");
    }
    this.status = STATUS_REJECTED;
    this.executionOutcome = outcomeSummary;
    this.decidedAt = timestamp;
    this.rejectedAt = timestamp;
    if (actor != null) this.lastActionBy = actor;
    if (updatedHistoryJson != null) this.transitionHistoryJson = updatedHistoryJson;
  }

  public void activateSimulated(String outcomeSummary) {
    activateSimulated(outcomeSummary, LocalDateTime.now(), null, null);
  }

  public void activateSimulated(String outcomeSummary, LocalDateTime timestamp, String actor, String updatedHistoryJson) {
    if (!STATUS_APPROVED.equals(this.status)) {
      throw new IllegalStateException("Cannot activate recommendation from status " + this.status + ".");
    }
    this.status = STATUS_ACTIVATED;
    this.executionOutcome = outcomeSummary;
    this.activatedAt = timestamp;
    if (actor != null) this.lastActionBy = actor;
    if (updatedHistoryJson != null) this.transitionHistoryJson = updatedHistoryJson;
  }

  public void completeWithMeasuredImpact(BigDecimal actualImpactInr, String outcomeSummary) {
    completeWithMeasuredImpact(actualImpactInr, outcomeSummary, LocalDateTime.now(), null, null);
  }

  public void completeWithMeasuredImpact(
      BigDecimal actualImpactInr,
      String outcomeSummary,
      LocalDateTime timestamp,
      String actor,
      String updatedHistoryJson) {
    if (!STATUS_ACTIVATED.equals(this.status)) {
      throw new IllegalStateException("Cannot complete recommendation from status " + this.status + ".");
    }
    if (this.activatedAt == null) {
      this.activatedAt = timestamp;
    }
    this.status = STATUS_COMPLETED;
    this.actualMeasuredImpactInr = actualImpactInr;
    this.executionOutcome = outcomeSummary;
    this.completedAt = timestamp;
    if (actor != null) this.lastActionBy = actor;
    if (updatedHistoryJson != null) this.transitionHistoryJson = updatedHistoryJson;
  }

  public void enrichPhase2Decision(
      String recommendationCategory,
      String reliabilityStatus,
      String dataQualityStatus,
      String eligibilityRequirements,
      String possibleTradeOffs,
      String structuredEvidenceJson,
      String comparisonAlternativesJson,
      String lastActionBy,
      String transitionHistoryJson) {
    this.recommendationCategory = recommendationCategory;
    this.reliabilityStatus = reliabilityStatus;
    this.dataQualityStatus = dataQualityStatus;
    this.eligibilityRequirements = eligibilityRequirements;
    this.possibleTradeOffs = possibleTradeOffs;
    this.structuredEvidenceJson = structuredEvidenceJson;
    this.comparisonAlternativesJson = comparisonAlternativesJson;
    this.lastActionBy = lastActionBy;
    this.transitionHistoryJson = transitionHistoryJson;
  }

  public void enrichEvidenceTrace(String supportingEvidence, BigDecimal largeUpiExposureInr) {
    if (supportingEvidence != null) {
      this.supportingEvidence = supportingEvidence;
    }
    if (largeUpiExposureInr != null) {
      this.largeUpiExposureInr = largeUpiExposureInr;
    }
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
  public String getRecommendationCategory() { return recommendationCategory; }
  public String getReliabilityStatus() { return reliabilityStatus; }
  public String getDataQualityStatus() { return dataQualityStatus; }
  public String getEligibilityRequirements() { return eligibilityRequirements; }
  public String getPossibleTradeOffs() { return possibleTradeOffs; }
  public String getStructuredEvidenceJson() { return structuredEvidenceJson; }
  public String getComparisonAlternativesJson() { return comparisonAlternativesJson; }
  public LocalDateTime getApprovedAt() { return approvedAt; }
  public LocalDateTime getRejectedAt() { return rejectedAt; }
  public LocalDateTime getActivatedAt() { return activatedAt; }
  public LocalDateTime getCompletedAt() { return completedAt; }
  public String getLastActionBy() { return lastActionBy; }
  public String getTransitionHistoryJson() { return transitionHistoryJson; }
  public String getSupportingEvidence() { return supportingEvidence; }
  public BigDecimal getLargeUpiExposureInr() {
    return largeUpiExposureInr != null ? largeUpiExposureInr : BigDecimal.ZERO;
  }
}
