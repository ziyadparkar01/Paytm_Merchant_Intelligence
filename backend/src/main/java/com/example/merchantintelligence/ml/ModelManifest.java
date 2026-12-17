package com.example.merchantintelligence.ml;

import java.util.List;
import java.util.Map;

/**
 * Full metadata, training provenance, scaler statistics, and held-out synthetic
 * test evaluation metrics bundled with the serialized Tribuo ML models.
 */
public record ModelManifest(
    String modelName,
    String modelVersion,
    String framework,
    String trainedAtIso,
    String datasetOrigin,
    String datasetPath,
    String evaluationDisclaimer,
    int totalSyntheticSamples,
    int trainSampleCount,
    int testSampleCount,
    double trendResidualStdInr,
    FeatureScaler scaler,
    Map<Integer, String> clusterSegmentMap,
    List<String> opportunityClasses,
    EvaluationMetrics evaluation
) {

  public record EvaluationMetrics(
      double kmeansInertia,
      double kmeansSilhouette,
      Map<String, Integer> testClusterDistribution,
      double anomalyPrecision,
      double anomalyRecall,
      double anomalyF1,
      double anomalyFalsePositiveRate,
      double classifierAccuracy,
      double classifierMacroF1,
      double classifierWeightedF1,
      Map<String, Double> classifierPerClassF1,
      double trendRmseInr,
      double trendMaeInr,
      double trendR2
  ) {
  }
}
