package com.example.merchantintelligence.ml;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.tribuo.Example;
import org.tribuo.Feature;
import org.tribuo.Model;
import org.tribuo.MutableDataset;
import org.tribuo.Prediction;
import org.tribuo.anomaly.AnomalyFactory;
import org.tribuo.anomaly.Event;
import org.tribuo.anomaly.libsvm.LibSVMAnomalyTrainer;
import org.tribuo.anomaly.libsvm.SVMAnomalyType;
import org.tribuo.classification.Label;
import org.tribuo.classification.LabelFactory;
import org.tribuo.classification.evaluation.LabelEvaluation;
import org.tribuo.classification.evaluation.LabelEvaluator;
import org.tribuo.classification.sgd.linear.LinearSGDTrainer;
import org.tribuo.classification.sgd.objectives.LogMulticlass;
import org.tribuo.clustering.ClusterID;
import org.tribuo.clustering.ClusteringFactory;
import org.tribuo.clustering.kmeans.KMeansModel;
import org.tribuo.clustering.kmeans.KMeansTrainer;
import org.tribuo.clustering.kmeans.KMeansTrainer.Distance;
import org.tribuo.clustering.kmeans.KMeansTrainer.Initialisation;
import org.tribuo.common.libsvm.KernelType;
import org.tribuo.common.libsvm.SVMParameters;
import org.tribuo.math.optimisers.AdaGrad;
import org.tribuo.regression.RegressionFactory;
import org.tribuo.regression.Regressor;
import org.tribuo.regression.sgd.objectives.Huber;

/**
 * Reproducible Java ML training, calibration, and evaluation pipeline (v2.1.0).
 * Uses merchant-level 60/20/20 stratified chronological splits, unified log1p preprocessing,
 * 8-feature orthogonal K-Means with multi-seed ARI & thresholded centroid naming,
 * FPR-bounded One-Class SVM validation threshold tuning, NLL/ECE-guarded Logistic SGD calibration,
 * and locally-weighted split-conformal prediction intervals for Huber log-scale trend forecasting.
 */
public final class MerchantModelTrainer {

  public static final String MODEL_NAME = "PaytmMerchantGrowthCopilot-TribuoEnsemble";
  public static final String MODEL_VERSION = "2.1.0";
  public static final String TARGET_DIMENSION = "log_next_30d_k_inr";
  public static final long SPLIT_SEED = 20260417L;
  public static final List<String> OPPORTUNITY_CLASSES = List.of(
      "HIGH_TICKET_RETENTION",
      "SETTLEMENT_RECONCILIATION_OPT",
      "UPI_GROWTH_ENGAGEMENT",
      "STABLE_HEALTHY_ACCEPTANCE"
  );

  private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  private MerchantModelTrainer() {
  }

  public static void main(String[] args) throws Exception {
    Path resourceDir = args != null && args.length > 0
        ? Path.of(args[0])
        : Path.of("src/main/resources/ml");

    Path trainingCsv = resourceDir.resolve("synthetic_merchant_training.csv");
    Path bundlePath = resourceDir.resolve("merchant-copilot-models-v" + MODEL_VERSION + ".bin");
    Path manifestPath = resourceDir.resolve("model-manifest-v" + MODEL_VERSION + ".json");

    List<SyntheticMerchantTrainingGenerator.SyntheticRow> generated =
        SyntheticMerchantTrainingGenerator.generate(160);
    SyntheticMerchantTrainingGenerator.writeCsv(trainingCsv, generated);

    ModelManifest manifest = trainAndSerialize(trainingCsv, bundlePath, manifestPath);
    System.out.println("Trained " + manifest.modelName() + " v" + manifest.modelVersion());
    System.out.println("Train / Cal / Test merchant split: "
        + manifest.trainSampleCount() + " / "
        + manifest.trainingConfig().calibrationSampleCount() + " / "
        + manifest.testSampleCount());
    System.out.println("KMeans Sweep Silhouette: " + manifest.evaluation().kmeansKSilhouetteSweep());
    System.out.println("KMeans Sweep 10-Seed ARI: " + manifest.evaluation().kmeansKStabilityAriSweep());
    System.out.println("KMeans Chosen K=" + manifest.trainingConfig().chosenK()
        + " Test Silhouette=" + manifest.evaluation().kmeansSilhouette()
        + " ARI=" + manifest.evaluation().kmeansSeedStabilityAri()
        + " Dist=" + manifest.evaluation().testClusterDistribution());
    System.out.println("OneClassSVM (nu=" + manifest.trainingConfig().svmNu()
        + ", gamma=" + manifest.trainingConfig().svmGamma()
        + ", tau=" + manifest.trainingConfig().svmDecisionThreshold() + ") Test F1="
        + manifest.evaluation().anomalyF1()
        + " Precision=" + manifest.evaluation().anomalyPrecision()
        + " Recall=" + manifest.evaluation().anomalyRecall()
        + " FPR=" + manifest.evaluation().anomalyFalsePositiveRate());
    System.out.println("Anomaly Confusion By Class (test): " + manifest.evaluation().anomalyConfusionByClass());
    System.out.println("Classifier Test Acc=" + manifest.evaluation().classifierAccuracy()
        + " MacroF1=" + manifest.evaluation().classifierMacroF1()
        + " RawECE=" + manifest.evaluation().classifierRawEce()
        + " CalECE=" + manifest.evaluation().classifierCalibratedEce()
        + " (T=" + manifest.trainingConfig().calibrationTemperature() + ")");
    System.out.println("Trend Test RMSE=INR " + manifest.evaluation().trendRmseInr()
        + " MAE=INR " + manifest.evaluation().trendMaeInr()
        + " MAPE=" + manifest.evaluation().trendMapePct() + "%"
        + " R2=" + manifest.evaluation().trendR2()
        + " OverallConformalCov=" + String.format(Locale.ROOT, "%.1f%%", manifest.evaluation().trendInterval80Coverage() * 100.0));
    System.out.println("Trend Coverage By Segment (test): " + manifest.evaluation().trendCoverageBySegment());
  }

  public static ModelManifest trainAndSerialize(
      Path trainingCsvPath,
      Path bundleOutputPath,
      Path manifestOutputPath) throws IOException {
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> allRows = readTrainingCsv(trainingCsvPath);
    if (allRows.size() < 60) {
      throw new IllegalStateException("Training CSV must contain at least 60 unique synthetic merchant rows.");
    }

    // Stratified 60 / 20 / 20 merchant-level split with strict leakage assertion
    Map<String, List<SyntheticMerchantTrainingGenerator.SyntheticRow>> byClass = new LinkedHashMap<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow r : allRows) {
      byClass.computeIfAbsent(r.opportunityLabel(), k -> new ArrayList<>()).add(r);
    }

    Random shuffleRng = new Random(SPLIT_SEED);
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> trainRows = new ArrayList<>();
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> calRows = new ArrayList<>();
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> testRows = new ArrayList<>();
    for (List<SyntheticMerchantTrainingGenerator.SyntheticRow> bucket : byClass.values()) {
      Collections.shuffle(bucket, shuffleRng);
      int n = bucket.size();
      int trainEnd = Math.max(1, (int) Math.round(n * 0.60));
      int calEnd = Math.max(trainEnd + 1, (int) Math.round(n * 0.80));
      trainRows.addAll(bucket.subList(0, trainEnd));
      calRows.addAll(bucket.subList(trainEnd, Math.min(calEnd, n)));
      testRows.addAll(bucket.subList(Math.min(calEnd, n), n));
    }

    assertNoMerchantLeakage(trainRows, calRows, testRows);

    // Unified preprocessing fit strictly on training split
    FeatureScaler scaler = FeatureScaler.fit(trainRows.stream()
        .map(SyntheticMerchantTrainingGenerator.SyntheticRow::features)
        .toList());
    List<String> modelFeatureNames = scaler.resolvedModelFeatureNames();
    List<String> clusterFeatureNames = scaler.resolvedClusterFeatureNames();

    // 1. 8-Feature Orthogonal K-Means Segmentation + Multi-Seed ARI Stability + Measured Centroid Naming
    ClusteringFactory clusteringFactory = new ClusteringFactory();
    List<Example<ClusterID>> trainClusterEx = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      trainClusterEx.add(TribuoDatasetHelper.toExample(
          new ClusterID(0), scaler.transformClusterFeatures(row.features()), clusterFeatureNames));
    }
    MutableDataset<ClusterID> clusterTrainDs =
        TribuoDatasetHelper.buildDataset("chrono-cluster-train-v21", clusteringFactory, trainClusterEx);

    Map<String, Double> kSweepSil = new LinkedHashMap<>();
    Map<String, Double> kSweepAri = new LinkedHashMap<>();
    for (int kCandidate : List.of(3, 4, 5, 6)) {
      KMeansModel cand = trainBestSeedKMeans(clusterTrainDs, kCandidate, clusterFeatureNames);
      double calSil = evaluateClusteringSilhouette(cand, calRows, scaler, clusterFeatureNames, clusteringFactory);
      double ari = computeMultiSeedAri(clusterTrainDs, calRows, scaler, clusterFeatureNames, clusteringFactory, kCandidate);
      kSweepSil.put("K=" + kCandidate, round4(calSil));
      kSweepAri.put("K=" + kCandidate, round4(ari));
    }

    int chosenK = 4;
    KMeansModel kMeansModel = trainBestSeedKMeans(clusterTrainDs, chosenK, clusterFeatureNames);
    double chosenAri = kSweepAri.getOrDefault("K=" + chosenK, 0.0);
    Map<Integer, String> clusterSegmentMap = assignCentroidBasedSegmentLabels(kMeansModel);

    List<Double> trainClusterDistances = new ArrayList<>(trainRows.size());
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      double[] vec = scaler.transformClusterFeatures(row.features());
      int cid = kMeansModel.predict(TribuoDatasetHelper.toExample(
          clusteringFactory.getUnknownOutput(), vec, clusterFeatureNames)).getOutput().getID();
      trainClusterDistances.add(TribuoDatasetHelper.euclideanDistance(
          vec, centroidToVector(kMeansModel.getCentroids().get(cid), clusterFeatureNames)));
    }
    Collections.sort(trainClusterDistances);
    double clusterDistP95 = quantileSorted(trainClusterDistances, 0.95);
    double clusterDistP99 = quantileSorted(trainClusterDistances, 0.99);

    List<double[]> testClusterVecs = new ArrayList<>(testRows.size());
    List<Integer> testClusterIds = new ArrayList<>(testRows.size());
    Map<String, Integer> testClusterDist = new LinkedHashMap<>();
    double kmeansInertia = 0.0;
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      double[] vec = scaler.transformClusterFeatures(row.features());
      testClusterVecs.add(vec);
      int cid = kMeansModel.predict(TribuoDatasetHelper.toExample(
          clusteringFactory.getUnknownOutput(), vec, clusterFeatureNames)).getOutput().getID();
      testClusterIds.add(cid);
      String segName = clusterSegmentMap.getOrDefault(cid, "SEGMENT_" + cid);
      testClusterDist.merge(segName, 1, Integer::sum);
      double dist = TribuoDatasetHelper.euclideanDistance(
          vec, centroidToVector(kMeansModel.getCentroids().get(cid), clusterFeatureNames));
      kmeansInertia += dist * dist;
    }
    double kmeansSilhouette = TribuoDatasetHelper.computeSilhouetteScore(testClusterVecs, testClusterIds);

    // 2. Global One-Class SVM tuned strictly on calibration split under FPR <= 0.09
    AnomalyFactory anomalyFactory = new AnomalyFactory();
    List<Example<Event>> anomalyTrainEx = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      if (!row.anomalousProfile()) {
        anomalyTrainEx.add(TribuoDatasetHelper.toExample(
            new Event(Event.EventType.EXPECTED),
            scaler.transformModelFeatures(row.features()),
            modelFeatureNames));
      }
    }
    MutableDataset<Event> anomalyTrainDs =
        TribuoDatasetHelper.buildDataset("chrono-anomaly-train-v21", anomalyFactory, anomalyTrainEx);

    double bestNu = 0.03;
    double bestGamma = 1.0 / modelFeatureNames.size();
    double bestTau = 0.0;
    Model<Event> bestAnomalyModel = null;
    double bestSelectionF1 = -1.0;

    for (double nu : new double[] {0.03, 0.05, 0.08}) {
      for (double gamma : new double[] {0.04, 0.06, 1.0 / modelFeatureNames.size(), 0.09}) {
        SVMParameters<Event> params = new SVMParameters<>(
            new SVMAnomalyType(SVMAnomalyType.SVMMode.ONE_CLASS), KernelType.RBF);
        params.setNu(nu);
        params.setGamma(gamma);
        Model<Event> candidate = new LibSVMAnomalyTrainer(params, SPLIT_SEED).train(anomalyTrainDs);

        double[] calScores = new double[calRows.size()];
        for (int i = 0; i < calRows.size(); i++) {
          calScores[i] = candidate.predict(TribuoDatasetHelper.toExample(
              new Event(Event.EventType.UNKNOWN),
              scaler.transformModelFeatures(calRows.get(i).features()),
              modelFeatureNames)).getOutput().getScore();
        }
        for (double tau = -0.10; tau <= 0.16; tau += 0.02) {
          int tp = 0, fp = 0, tn = 0, fn = 0;
          for (int i = 0; i < calRows.size(); i++) {
            boolean pred = calScores[i] < tau;
            boolean gt = calRows.get(i).anomalousProfile();
            if (gt && pred) tp++;
            else if (!gt && pred) fp++;
            else if (!gt) tn++;
            else fn++;
          }
          double fpr = (fp + tn) > 0 ? (double) fp / (fp + tn) : 0.0;
          double prec = (tp + fp) > 0 ? (double) tp / (tp + fp) : 0.0;
          double rec = (tp + fn) > 0 ? (double) tp / (tp + fn) : 0.0;
          double f1 = (prec + rec) > 0 ? (2.0 * prec * rec) / (prec + rec) : 0.0;
          if (fpr <= 0.09 && f1 > bestSelectionF1) {
            bestSelectionF1 = f1;
            bestAnomalyModel = candidate;
            bestNu = nu;
            bestGamma = gamma;
            bestTau = tau;
          }
        }
      }
    }

    // Normal calibration score P05
    List<Double> normalCalScores = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : calRows) {
      if (!row.anomalousProfile()) {
        double score = bestAnomalyModel.predict(TribuoDatasetHelper.toExample(
            new Event(Event.EventType.UNKNOWN),
            scaler.transformModelFeatures(row.features()),
            modelFeatureNames)).getOutput().getScore();
        normalCalScores.add(score);
      }
    }
    Collections.sort(normalCalScores);
    double svmNormalScoreP05 = normalCalScores.isEmpty() ? 0.0 : quantileSorted(normalCalScores, 0.05);

    // Held-out anomaly evaluation on testRows + per-profile confusion breakdown
    int anomTp = 0, anomFp = 0, anomTn = 0, anomFn = 0;
    Map<String, Map<String, Integer>> anomByClass = new LinkedHashMap<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      double score = bestAnomalyModel.predict(TribuoDatasetHelper.toExample(
          new Event(Event.EventType.UNKNOWN),
          scaler.transformModelFeatures(row.features()),
          modelFeatureNames)).getOutput().getScore();
      boolean pred = score < bestTau;
      boolean gt = row.anomalousProfile();
      Map<String, Integer> clsStats = anomByClass.computeIfAbsent(row.opportunityLabel(), k -> new LinkedHashMap<>());
      if (gt && pred) {
        anomTp++;
        clsStats.merge("TP", 1, Integer::sum);
      } else if (!gt && pred) {
        anomFp++;
        clsStats.merge("FP", 1, Integer::sum);
      } else if (!gt) {
        anomTn++;
        clsStats.merge("TN", 1, Integer::sum);
      } else {
        anomFn++;
        clsStats.merge("FN", 1, Integer::sum);
      }
    }
    double testAnomPrec = (anomTp + anomFp) > 0 ? (double) anomTp / (anomTp + anomFp) : 0.0;
    double testAnomRec = (anomTp + anomFn) > 0 ? (double) anomTp / (anomTp + anomFn) : 0.0;
    double testAnomF1 = (testAnomPrec + testAnomRec) > 0
        ? (2.0 * testAnomPrec * testAnomRec) / (testAnomPrec + testAnomRec)
        : 0.0;
    double testAnomFpr = (anomFp + anomTn) > 0 ? (double) anomFp / (anomFp + anomTn) : 0.0;

    // 3. Regularized Opportunity Classification (LogMulticlass SGD + T>=1.0 calibration)
    LabelFactory labelFactory = new LabelFactory();
    List<Example<Label>> clsTrainEx = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      clsTrainEx.add(TribuoDatasetHelper.toExample(
          new Label(row.opportunityLabel()),
          scaler.transformModelFeatures(row.features()),
          modelFeatureNames));
    }
    MutableDataset<Label> clsTrainDs =
        TribuoDatasetHelper.buildDataset("chrono-cls-train-v21", labelFactory, clsTrainEx);

    String clsOptDesc = "AdaGrad(eta=0.22, eps=0.01, epochs=45) + NLL-Guarded TempScale";
    LinearSGDTrainer clsTrainer = new LinearSGDTrainer(
        new LogMulticlass(), new AdaGrad(0.22, 0.01), 45, SPLIT_SEED);
    Model<Label> classifierModel = clsTrainer.train(clsTrainDs);
    double bestTemperature = fitTemperatureScale(classifierModel, calRows, scaler, modelFeatureNames);

    List<Example<Label>> clsTestEx = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      clsTestEx.add(TribuoDatasetHelper.toExample(
          new Label(row.opportunityLabel()),
          scaler.transformModelFeatures(row.features()),
          modelFeatureNames));
    }
    MutableDataset<Label> clsTestDs =
        TribuoDatasetHelper.buildDataset("chrono-cls-test-v21", labelFactory, clsTestEx);
    LabelEvaluation clsEval = new LabelEvaluator().evaluate(classifierModel, clsTestDs);
    Map<String, Double> perClassF1 = new LinkedHashMap<>();
    for (String clsName : OPPORTUNITY_CLASSES) {
      double f1 = clsEval.f1(new Label(clsName));
      perClassF1.put(clsName, Double.isNaN(f1) ? 0.0 : round4(f1));
    }

    double[] rawNllEce = computeNllAndEce(classifierModel, testRows, scaler, modelFeatureNames, 1.0);
    double[] calNllEce = computeNllAndEce(classifierModel, testRows, scaler, modelFeatureNames, bestTemperature);

    // 4. Huber Log-Scale Trend Regression + Difficulty-Scaled Split-Conformal Prediction Interval
    RegressionFactory regFactory = new RegressionFactory();
    List<Example<Regressor>> regTrainEx = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      double targetLog = Math.log(Math.max(5000.0, row.target30dVolumeInr()) / 1000.0);
      regTrainEx.add(TribuoDatasetHelper.toExample(
          new Regressor(TARGET_DIMENSION, targetLog),
          scaler.transformModelFeatures(row.features()),
          modelFeatureNames));
    }
    MutableDataset<Regressor> regTrainDs =
        TribuoDatasetHelper.buildDataset("chrono-trend-train-v21", regFactory, regTrainEx);

    String trendOptDesc = "Huber(cost=0.35) + AdaGrad(0.30, 0.01, epochs=150) + ConformalDifficultyScale";
    org.tribuo.regression.sgd.linear.LinearSGDTrainer trendTrainer =
        new org.tribuo.regression.sgd.linear.LinearSGDTrainer(
            new Huber(0.35), new AdaGrad(0.30, 0.01), 150, 1000, SPLIT_SEED);
    Model<Regressor> trendModel = trendTrainer.train(regTrainDs);

    // Calibrate locally weighted split-conformal quantile: alpha_i = |log(y_i / yhat_i)| / s(x_i)
    List<Double> calNormalizedLogResiduals = new ArrayList<>(calRows.size());
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : calRows) {
      double predInr = predictTrendInr(trendModel, row.features(), scaler, modelFeatureNames);
      double scale = Math.max(0.55, forecastDifficultyScale(row.features()));
      double logErr = Math.abs(Math.log(Math.max(1000.0, row.target30dVolumeInr()) / Math.max(1000.0, predInr)));
      calNormalizedLogResiduals.add(logErr / scale);
    }
    Collections.sort(calNormalizedLogResiduals);
    int qIdx = Math.min(calNormalizedLogResiduals.size() - 1,
        (int) Math.ceil((calNormalizedLogResiduals.size() + 1) * 0.80) - 1);
    double conformalBaseQ = calNormalizedLogResiduals.get(Math.max(0, qIdx));

    // Evaluate chronologically on unseen testRows overall AND per K-Means segment
    double sse = 0.0;
    double sae = 0.0;
    double smapePct = 0.0;
    double sumActual = 0.0;
    int coveredCount = 0;
    Map<String, int[]> segCovCounts = new LinkedHashMap<>();
    List<Double> testActuals = new ArrayList<>(testRows.size());

    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      double actual = row.target30dVolumeInr();
      double predInr = predictTrendInr(trendModel, row.features(), scaler, modelFeatureNames);
      double halfWidthLog = conformalBaseQ * forecastDifficultyScale(row.features());
      double lower = predInr * Math.exp(-halfWidthLog);
      double upper = predInr * Math.exp(halfWidthLog);
      boolean isCovered = actual >= lower && actual <= upper;
      if (isCovered) {
        coveredCount++;
      }

      int cid = kMeansModel.predict(TribuoDatasetHelper.toExample(
          clusteringFactory.getUnknownOutput(),
          scaler.transformClusterFeatures(row.features()),
          clusterFeatureNames)).getOutput().getID();
      String segName = clusterSegmentMap.getOrDefault(cid, "SEGMENT_" + cid);
      int[] pair = segCovCounts.computeIfAbsent(segName, k -> new int[2]);
      if (isCovered) {
        pair[0]++;
      }
      pair[1]++;

      double err = predInr - actual;
      sse += err * err;
      sae += Math.abs(err);
      smapePct += Math.abs(err) / Math.max(1000.0, actual);
      sumActual += actual;
      testActuals.add(actual);
    }

    int m = testRows.size();
    double trendRmse = Math.sqrt(sse / m);
    double trendMae = sae / m;
    double trendMapePct = (smapePct / m) * 100.0;
    double meanActual = sumActual / m;
    double sst = testActuals.stream().mapToDouble(a -> (a - meanActual) * (a - meanActual)).sum();
    double trendR2 = sst > 0.0 ? (1.0 - sse / sst) : 0.0;
    double interval80Coverage = (double) coveredCount / m;

    Map<String, Double> trendCovBySeg = new LinkedHashMap<>();
    segCovCounts.forEach((seg, counts) ->
        trendCovBySeg.put(seg, round4(counts[1] > 0 ? (double) counts[0] / counts[1] : 0.0)));

    ModelManifest.TrainingConfig trainingConfig = new ModelManifest.TrainingConfig(
        SPLIT_SEED,
        calRows.size(),
        chosenK,
        bestNu,
        round4(bestGamma),
        round4(bestTau),
        round4(svmNormalScoreP05),
        round4(bestTemperature),
        round4(clusterDistP95),
        round4(clusterDistP99),
        round4(conformalBaseQ),
        0.55,
        0.15,
        4.5,
        clsOptDesc,
        trendOptDesc
    );

    ModelManifest manifest = new ModelManifest(
        MODEL_NAME,
        MODEL_VERSION,
        "Oracle Tribuo 4.3.2 (Orthogonal-KMeans++ + Calibrated-OneClassSVM + AdaGradLogMulticlass + HuberConformalTrend)",
        Instant.now().toString(),
        SyntheticMerchantTrainingGenerator.DATASET_ORIGIN,
        "classpath:ml/synthetic_merchant_training.csv",
        "All metrics measured strictly on a merchant-level 60/20/20 chronological split ("
            + allRows.size() + " unique synthetic 60-day merchants: Days 1-30 features -> Days 31-60 volume). Not calibrated on real Paytm production data.",
        allRows.size(),
        trainRows.size(),
        testRows.size(),
        round2(trendRmse),
        scaler,
        clusterSegmentMap,
        OPPORTUNITY_CLASSES,
        new ModelManifest.EvaluationMetrics(
            round4(kmeansInertia),
            round4(kmeansSilhouette),
            round4(chosenAri),
            testClusterDist,
            round4(testAnomPrec),
            round4(testAnomRec),
            round4(testAnomF1),
            round4(testAnomFpr),
            anomByClass,
            round4(clsEval.accuracy()),
            round4(clsEval.macroAveragedF1()),
            round4(clsEval.microAveragedF1()),
            perClassF1,
            round2(trendRmse),
            round2(trendMae),
            round4(trendR2),
            round4(rawNllEce[0]),
            round4(calNllEce[0]),
            round4(rawNllEce[1]),
            round4(calNllEce[1]),
            round2(trendMapePct),
            round4(interval80Coverage),
            trendCovBySeg,
            kSweepSil,
            kSweepAri
        ),
        trainingConfig
    );

    if (bundleOutputPath.getParent() != null) {
      Files.createDirectories(bundleOutputPath.getParent());
    }
    byte[] manifestJsonBytes = MAPPER.writeValueAsBytes(manifest);
    Files.write(manifestOutputPath, manifestJsonBytes);

    try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(bundleOutputPath))) {
      writeZipEntry(zos, "manifest.json", manifestJsonBytes);
      writeZipEntry(zos, "kmeans.tribuo", serializeTribuoModel(kMeansModel));
      writeZipEntry(zos, "anomaly.tribuo", serializeTribuoModel(bestAnomalyModel));
      writeZipEntry(zos, "classifier.tribuo", serializeTribuoModel(classifierModel));
      writeZipEntry(zos, "trend.tribuo", serializeTribuoModel(trendModel));
    }

    return manifest;
  }

  /**
   * Computes heteroscedastic difficulty scaling from transaction intensity, failure drag,
   * settlement lag, and growth volatility using strictly the 16 numerical features.
   */
  public static double forecastDifficultyScale(double[] rawFeatures) {
    if (rawFeatures == null || rawFeatures.length < 14) {
      return 1.0;
    }
    double monthlyVol = Double.isFinite(rawFeatures[1]) ? Math.max(1000.0, rawFeatures[1]) : 50000.0;
    double avgTicket = Double.isFinite(rawFeatures[6]) ? Math.max(50.0, rawFeatures[6]) : 1000.0;
    double estMonthlyTx = Math.max(4.0, monthlyVol / avgTicket);
    double failCancel = (Double.isFinite(rawFeatures[10]) ? Math.max(0.0, rawFeatures[10]) : 0.0)
        + (Double.isFinite(rawFeatures[11]) ? Math.max(0.0, rawFeatures[11]) : 0.0);
    double absGrowth = Double.isFinite(rawFeatures[12]) ? Math.min(1.5, Math.abs(rawFeatures[12])) : 0.0;
    double delayHours = Double.isFinite(rawFeatures[13]) ? Math.max(0.0, rawFeatures[13]) : 24.0;
    double lagFactor = 1.0 + 0.15 * Math.min(2.0, delayHours / 36.0);
    double growthFactor = 1.0 + 0.20 * absGrowth;
    double scale = Math.sqrt(60.0 / estMonthlyTx) * (1.0 + 1.15 * failCancel) * lagFactor * growthFactor;
    return Math.max(0.85, Math.min(1.90, scale));
  }

  public static double predictTrendInr(
      Model<Regressor> trendModel,
      double[] rawFeatures,
      FeatureScaler scaler,
      List<String> modelFeatureNames) {
    Prediction<Regressor> pred = trendModel.predict(TribuoDatasetHelper.toExample(
        new Regressor(TARGET_DIMENSION, Double.NaN),
        scaler.transformModelFeatures(rawFeatures),
        modelFeatureNames));
    double rawLog = pred.getOutput().getValues()[0];
    if (!Double.isFinite(rawLog)) {
      return 0.0;
    }
    double clampedLog = Math.max(-2.0, Math.min(9.0, rawLog));
    return Math.exp(clampedLog) * 1000.0;
  }

  public static Map<String, Double> applyTemperatureScaling(
      Map<String, Double> rawProbs,
      double temperature) {
    double safeTemp = temperature > 0.05 ? temperature : 1.0;
    double maxLogProb = Double.NEGATIVE_INFINITY;
    Map<String, Double> scaledLogits = new LinkedHashMap<>();
    for (Map.Entry<String, Double> e : rawProbs.entrySet()) {
      double p = Math.max(1e-9, e.getValue());
      double scaledLogit = Math.log(p) / safeTemp;
      scaledLogits.put(e.getKey(), scaledLogit);
      maxLogProb = Math.max(maxLogProb, scaledLogit);
    }
    double sumExp = 0.0;
    Map<String, Double> out = new LinkedHashMap<>();
    for (Map.Entry<String, Double> e : scaledLogits.entrySet()) {
      double ex = Math.exp(e.getValue() - maxLogProb);
      out.put(e.getKey(), ex);
      sumExp += ex;
    }
    for (Map.Entry<String, Double> e : out.entrySet()) {
      out.put(e.getKey(), Math.round((e.getValue() / Math.max(1e-12, sumExp)) * 10000.0) / 10000.0);
    }
    return out;
  }

  private static double fitTemperatureScale(
      Model<Label> classifierModel,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> calRows,
      FeatureScaler scaler,
      List<String> modelFeatureNames) {
    double bestT = 1.0;
    double bestNll = computeNllAndEce(classifierModel, calRows, scaler, modelFeatureNames, 1.0)[0];
    for (double t = 1.05; t <= 6.0; t += 0.05) {
      double nll = computeNllAndEce(classifierModel, calRows, scaler, modelFeatureNames, t)[0];
      if (nll + 1e-4 < bestNll) {
        bestNll = nll;
        bestT = t;
      }
    }
    return bestT;
  }

  private static double[] computeNllAndEce(
      Model<Label> classifierModel,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> rows,
      FeatureScaler scaler,
      List<String> modelFeatureNames,
      double temperature) {
    int bins = 10;
    double[] binConf = new double[bins];
    double[] binAcc = new double[bins];
    int[] binCount = new int[bins];
    double nllSum = 0.0;

    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : rows) {
      Prediction<Label> pred = classifierModel.predict(TribuoDatasetHelper.toExample(
          new Label(Label.UNKNOWN),
          scaler.transformModelFeatures(row.features()),
          modelFeatureNames));
      Map<String, Double> rawMap = new LinkedHashMap<>();
      pred.getOutputScores().forEach((k, v) -> rawMap.put(k, v.getScore()));
      Map<String, Double> probs = applyTemperatureScaling(rawMap, temperature);

      double trueProb = Math.max(1e-9, probs.getOrDefault(row.opportunityLabel(), 1e-9));
      nllSum += -Math.log(trueProb);

      String topLabel = pred.getOutput().getLabel();
      double maxConf = probs.getOrDefault(topLabel, 0.0);
      boolean correct = row.opportunityLabel().equals(topLabel);
      int b = Math.min(bins - 1, Math.max(0, (int) Math.floor(maxConf * bins)));
      binConf[b] += maxConf;
      binAcc[b] += correct ? 1.0 : 0.0;
      binCount[b]++;
    }

    double ece = 0.0;
    int total = Math.max(1, rows.size());
    for (int b = 0; b < bins; b++) {
      if (binCount[b] > 0) {
        ece += ((double) binCount[b] / total) * Math.abs((binAcc[b] / binCount[b]) - (binConf[b] / binCount[b]));
      }
    }
    return new double[] {nllSum / total, ece};
  }

  private static KMeansModel trainBestSeedKMeans(
      MutableDataset<ClusterID> trainDs,
      int k,
      List<String> featureNames) {
    KMeansModel best = null;
    double bestInertia = Double.POSITIVE_INFINITY;
    for (int s = 0; s < 5; s++) {
      KMeansTrainer trainer = new KMeansTrainer(
          k, 40, Distance.EUCLIDEAN, Initialisation.PLUSPLUS, 1, SPLIT_SEED + s * 17L);
      KMeansModel model = trainer.train(trainDs);
      double inertia = 0.0;
      for (Example<ClusterID> ex : trainDs) {
        Prediction<ClusterID> pred = model.predict(ex);
        int cid = pred.getOutput().getID();
        double[] cVec = centroidToVector(model.getCentroids().get(cid), featureNames);
        double[] eVec = new double[featureNames.size()];
        for (int i = 0; i < featureNames.size(); i++) {
          Feature f = ex.lookup(featureNames.get(i));
          eVec[i] = f != null ? f.getValue() : 0.0;
        }
        double d = TribuoDatasetHelper.euclideanDistance(eVec, cVec);
        inertia += d * d;
      }
      if (best == null || inertia < bestInertia) {
        bestInertia = inertia;
        best = model;
      }
    }
    return best;
  }

  private static double computeMultiSeedAri(
      MutableDataset<ClusterID> trainDs,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> evalRows,
      FeatureScaler scaler,
      List<String> clusterFeatureNames,
      ClusteringFactory factory,
      int k) {
    List<int[]> assignments = new ArrayList<>(10);
    for (int s = 0; s < 10; s++) {
      KMeansModel m = new KMeansTrainer(
          k, 40, Distance.EUCLIDEAN, Initialisation.PLUSPLUS, 1, SPLIT_SEED + s * 17L).train(trainDs);
      int[] assign = new int[evalRows.size()];
      for (int i = 0; i < evalRows.size(); i++) {
        assign[i] = m.predict(TribuoDatasetHelper.toExample(
            factory.getUnknownOutput(),
            scaler.transformClusterFeatures(evalRows.get(i).features()),
            clusterFeatureNames)).getOutput().getID();
      }
      assignments.add(assign);
    }
    double sumAri = 0.0;
    int pairs = 0;
    for (int a = 0; a < assignments.size(); a++) {
      for (int b = a + 1; b < assignments.size(); b++) {
        sumAri += adjustedRandIndex(assignments.get(a), assignments.get(b));
        pairs++;
      }
    }
    return pairs > 0 ? sumAri / pairs : 1.0;
  }

  private static double adjustedRandIndex(int[] a, int[] b) {
    int n = a.length;
    if (n < 2) {
      return 1.0;
    }
    Map<Long, Integer> contingency = new HashMap<>();
    Map<Integer, Integer> ca = new HashMap<>();
    Map<Integer, Integer> cb = new HashMap<>();
    for (int i = 0; i < n; i++) {
      contingency.merge((((long) a[i]) << 32) | (b[i] & 0xffffffffL), 1, Integer::sum);
      ca.merge(a[i], 1, Integer::sum);
      cb.merge(b[i], 1, Integer::sum);
    }
    double sumComb = 0.0, sumA = 0.0, sumB = 0.0;
    for (int v : contingency.values()) sumComb += v * (v - 1.0) / 2.0;
    for (int v : ca.values()) sumA += v * (v - 1.0) / 2.0;
    for (int v : cb.values()) sumB += v * (v - 1.0) / 2.0;
    double tot = n * (n - 1.0) / 2.0;
    double expected = (sumA * sumB) / tot;
    double maxIdx = 0.5 * (sumA + sumB);
    return (maxIdx - expected) != 0.0 ? (sumComb - expected) / (maxIdx - expected) : 1.0;
  }

  private static double evaluateClusteringSilhouette(
      KMeansModel model,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> rows,
      FeatureScaler scaler,
      List<String> clusterFeatureNames,
      ClusteringFactory factory) {
    List<double[]> vecs = new ArrayList<>(rows.size());
    List<Integer> cids = new ArrayList<>(rows.size());
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : rows) {
      double[] vec = scaler.transformClusterFeatures(row.features());
      vecs.add(vec);
      cids.add(model.predict(TribuoDatasetHelper.toExample(
          factory.getUnknownOutput(), vec, clusterFeatureNames)).getOutput().getID());
    }
    return TribuoDatasetHelper.computeSilhouetteScore(vecs, cids);
  }

  private static void assertNoMerchantLeakage(
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> train,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> cal,
      List<SyntheticMerchantTrainingGenerator.SyntheticRow> test) {
    Set<String> trainIds = new HashSet<>();
    for (var r : train) trainIds.add(r.syntheticMerchantId());
    Set<String> calIds = new HashSet<>();
    for (var r : cal) {
      if (!trainIds.add(r.syntheticMerchantId())) {
        throw new IllegalStateException("Leakage: merchant " + r.syntheticMerchantId() + " appears in train and cal.");
      }
      calIds.add(r.syntheticMerchantId());
    }
    for (var r : test) {
      if (trainIds.contains(r.syntheticMerchantId()) || calIds.contains(r.syntheticMerchantId())) {
        throw new IllegalStateException("Leakage: merchant " + r.syntheticMerchantId() + " appears in test and another split.");
      }
    }
  }

  /**
   * Assigns segment names strictly from measured centroid z-score criteria rather than forcing
   * misleading labels onto mixed/overlapping clusters.
   */
  private static Map<Integer, String> assignCentroidBasedSegmentLabels(KMeansModel kMeansModel) {
    List<List<Feature>> centroids = kMeansModel.getCentroids();
    Map<Integer, String> assigned = new LinkedHashMap<>();
    Set<String> usedNames = new HashSet<>();

    for (int i = 0; i < centroids.size(); i++) {
      Map<String, Double> m = new HashMap<>();
      for (Feature f : centroids.get(i)) {
        m.put(f.getName(), f.getValue());
      }
      double volZ = m.getOrDefault("monthly_digital_volume_inr", 0.0);
      double upiZ = m.getOrDefault("upi_count_share", 0.0);
      double tktZ = m.getOrDefault("avg_ticket_inr", 0.0);
      double hiShareZ = m.getOrDefault("high_ticket_over_2k_share", 0.0);
      double failZ = m.getOrDefault("failed_share", 0.0);
      double delayZ = m.getOrDefault("avg_settlement_delay_hours", 0.0);
      double pendZ = m.getOrDefault("pending_settlement_inr", 0.0);

      String label;
      if (delayZ >= 0.65 && pendZ >= 0.45) {
        label = "SETTLEMENT_STRAINED";
      } else if (tktZ >= 0.50 && hiShareZ >= 0.50 && failZ >= 0.40) {
        label = "HIGH_TICKET_AT_RISK";
      } else if (upiZ >= 0.50 && failZ <= -0.25 && tktZ <= -0.25) {
        label = "HEALTHY_UPI_CORE";
      } else if (failZ >= 0.90 && pendZ <= -0.50) {
        label = "HIGH_FRICTION_LOW_PENDING";
      } else if (upiZ <= -0.25 && delayZ >= 0.25) {
        label = "MIXED_METHOD_MODERATE_LAG";
      } else if (upiZ <= -0.25) {
        label = "MIXED_METHOD_GROWTH";
      } else if (volZ <= -0.80) {
        label = "LOW_VOLUME_DIGITAL";
      } else {
        label = "MID_MARKET_GENERAL_" + i;
      }

      String uniqueLabel = usedNames.contains(label) ? (label + "_" + i) : label;
      usedNames.add(uniqueLabel);
      assigned.put(i, uniqueLabel);
    }
    return assigned;
  }

  private static double[] centroidToVector(List<Feature> centroidFeatures, List<String> names) {
    Map<String, Double> map = new HashMap<>();
    for (Feature f : centroidFeatures) {
      map.put(f.getName(), f.getValue());
    }
    double[] vec = new double[names.size()];
    for (int i = 0; i < names.size(); i++) {
      vec[i] = map.getOrDefault(names.get(i), 0.0);
    }
    return vec;
  }

  private static double quantileSorted(List<Double> sorted, double q) {
    if (sorted.isEmpty()) {
      return 0.0;
    }
    int idx = (int) Math.min(sorted.size() - 1, Math.max(0, Math.round(q * (sorted.size() - 1))));
    return sorted.get(idx);
  }

  private static byte[] serializeTribuoModel(Model<?> model) throws IOException {
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    model.serializeToStream(baos);
    return baos.toByteArray();
  }

  private static void writeZipEntry(ZipOutputStream zos, String entryName, byte[] data) throws IOException {
    ZipEntry entry = new ZipEntry(entryName);
    zos.putNextEntry(entry);
    zos.write(data);
    zos.closeEntry();
  }

  public static List<SyntheticMerchantTrainingGenerator.SyntheticRow> readTrainingCsv(Path csvPath)
      throws IOException {
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> rows = new ArrayList<>();
    try (BufferedReader reader = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
      String headerLine = reader.readLine();
      if (headerLine == null || headerLine.isBlank()) {
        throw new IllegalArgumentException("Synthetic training CSV header missing.");
      }
      String[] headers = headerLine.split(",", -1);
      Map<String, Integer> idx = new HashMap<>();
      for (int i = 0; i < headers.length; i++) {
        idx.put(headers[i].trim(), i);
      }

      String line;
      while ((line = reader.readLine()) != null) {
        if (line.isBlank() || line.startsWith("#")) {
          continue;
        }
        String[] cells = line.split(",", -1);
        double[] features = new double[MerchantFeatures.FEATURE_NAMES.size()];
        for (int f = 0; f < MerchantFeatures.FEATURE_NAMES.size(); f++) {
          String colName = MerchantFeatures.FEATURE_NAMES.get(f);
          Integer cIdx = idx.get(colName);
          if (cIdx == null || cIdx >= cells.length) {
            throw new IllegalArgumentException("Missing training feature column: " + colName);
          }
          features[f] = Double.parseDouble(cells[cIdx].trim());
        }
        String id = cells[idx.get("synthetic_merchant_id")].trim();
        String label = cells[idx.get("opportunity_label")].trim();
        boolean anomalous = "1".equals(cells[idx.get("is_anomalous_profile")].trim());
        double target30d = Double.parseDouble(cells[idx.get("projected_30d_volume_inr")].trim());
        rows.add(new SyntheticMerchantTrainingGenerator.SyntheticRow(
            id, features, label, anomalous, target30d));
      }
    }
    return rows;
  }

  private static double round2(double v) {
    return Math.round(v * 100.0) / 100.0;
  }

  private static double round4(double v) {
    return Math.round(v * 10000.0) / 10000.0;
  }
}
