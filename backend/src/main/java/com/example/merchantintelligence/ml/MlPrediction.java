package com.example.merchantintelligence.ml;

import java.util.List;
import java.util.Map;

/**
 * Combined multi-model inference output produced strictly by loaded Tribuo models.
 * Explicitly separates Out-of-Distribution / support gating (outOfDistribution & reliabilityStatus)
 * from validated in-distribution behavioral anomaly detection (anomalous & anomalyScore).
 */
public record MlPrediction(
    int clusterId,
    String merchantSegment,
    double clusterDistance,
    boolean anomalous,
    double anomalyScore,
    String opportunityType,
    double opportunityConfidence,
    Map<String, Double> classProbabilities,
    double projected30dVolumeInr,
    double forecastLowerInr,
    double forecastUpperInr,
    Map<String, Double> topZScoreDrivers,
    String modelName,
    String modelVersion,
    String trainedAtIso,
    String analyzedAtIso,
    PredictionReliability reliabilityStatus,
    List<String> reliabilityReasons,
    double rawMaxProbability,
    double probabilityMargin,
    double maxOutlierZScore,
    boolean outOfDistribution
) {

  public MlPrediction(
      int clusterId,
      String merchantSegment,
      double clusterDistance,
      boolean anomalous,
      double anomalyScore,
      String opportunityType,
      double opportunityConfidence,
      Map<String, Double> classProbabilities,
      double projected30dVolumeInr,
      double forecastLowerInr,
      double forecastUpperInr,
      Map<String, Double> topZScoreDrivers,
      String modelName,
      String modelVersion,
      String trainedAtIso,
      String analyzedAtIso) {
    this(clusterId, merchantSegment, clusterDistance, anomalous, anomalyScore,
        opportunityType, opportunityConfidence, classProbabilities,
        projected30dVolumeInr, forecastLowerInr, forecastUpperInr,
        topZScoreDrivers, modelName, modelVersion, trainedAtIso, analyzedAtIso,
        PredictionReliability.VALID, List.of(), opportunityConfidence, 0.0, 0.0, false);
  }
}
