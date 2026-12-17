package com.example.merchantintelligence.ml;

import java.util.Map;

/**
 * Combined multi-model inference output produced strictly by loaded Tribuo models.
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
    String analyzedAtIso
) {
}
