package com.example.merchantintelligence.ml;

import java.util.List;
import java.util.Map;

/**
 * Full metadata, training configuration, preprocessing scaler, reliability thresholds,
 * and held-out chronological synthetic test evaluation metrics bundled with the serialized Tribuo models.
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
    EvaluationMetrics evaluation,
    TrainingConfig trainingConfig
) {

  public ModelManifest(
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
      EvaluationMetrics evaluation) {
    this(modelName, modelVersion, framework, trainedAtIso, datasetOrigin, datasetPath,
        evaluationDisclaimer, totalSyntheticSamples, trainSampleCount, testSampleCount,
        trendResidualStdInr, scaler, clusterSegmentMap, opportunityClasses, evaluation, null);
  }

  public record TrainingConfig(
      long splitSeed,
      int calibrationSampleCount,
      int chosenK,
      double svmNu,
      double svmGamma,
      double svmDecisionThreshold,
      double svmNormalScoreP05,
      double calibrationTemperature,
      double clusterDistanceP95,
      double clusterDistanceP99,
      double conformalLogResidualQ80,
      double minValidConfidence,
      double minProbabilityMargin,
      double maxValidOutlierZ,
      String classifierOptimiser,
      String trendLossAndOptimiser
  ) {
  }

  public record EvaluationMetrics(
      double kmeansInertia,
      double kmeansSilhouette,
      double kmeansSeedStabilityAri,
      Map<String, Integer> testClusterDistribution,
      double anomalyPrecision,
      double anomalyRecall,
      double anomalyF1,
      double anomalyFalsePositiveRate,
      Map<String, Map<String, Integer>> anomalyConfusionByClass,
      double classifierAccuracy,
      double classifierMacroF1,
      double classifierWeightedF1,
      Map<String, Double> classifierPerClassF1,
      double trendRmseInr,
      double trendMaeInr,
      double trendR2,
      double classifierRawNll,
      double classifierCalibratedNll,
      double classifierRawEce,
      double classifierCalibratedEce,
      double trendMapePct,
      double trendInterval80Coverage,
      Map<String, Double> trendCoverageBySegment,
      Map<String, Double> kmeansKSilhouetteSweep,
      Map<String, Double> kmeansKStabilityAriSweep
  ) {
  }
}
