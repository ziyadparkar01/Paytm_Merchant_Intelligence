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
import org.tribuo.anomaly.evaluation.AnomalyEvaluation;
import org.tribuo.anomaly.evaluation.AnomalyEvaluator;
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
import org.tribuo.regression.evaluation.RegressionEvaluation;
import org.tribuo.regression.evaluation.RegressionEvaluator;
import org.tribuo.regression.sgd.objectives.SquaredLoss;

/**
 * Reproducible Java ML training pipeline using Oracle Tribuo 4.3.2.
 * Reads synthetic merchant training CSV, applies stratified 80/20 split, trains
 * K-Means clustering, One-Class SVM anomaly detector, SGD multiclass classifier,
 * and SGD linear trend regressor, evaluates all four on held-out 20% test data,
 * and serializes versioned model artifacts + manifest JSON.
 */
public final class MerchantModelTrainer {

  public static final String MODEL_NAME = "PaytmMerchantGrowthCopilot-TribuoEnsemble";
  public static final String MODEL_VERSION = "1.0.0";
  public static final String TARGET_DIMENSION = "projected_30d_k_inr";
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
        SyntheticMerchantTrainingGenerator.generate(120);
    SyntheticMerchantTrainingGenerator.writeCsv(trainingCsv, generated);

    ModelManifest manifest = trainAndSerialize(trainingCsv, bundlePath, manifestPath);
    System.out.println("Trained " + manifest.modelName() + " v" + manifest.modelVersion());
    System.out.println("Train/Test split: " + manifest.trainSampleCount() + " / " + manifest.testSampleCount());
    System.out.println("KMeans Silhouette (test): " + String.format(Locale.ROOT, "%.4f", manifest.evaluation().kmeansSilhouette()));
    System.out.println("OneClassSVM F1 (test): " + String.format(Locale.ROOT, "%.4f", manifest.evaluation().anomalyF1()));
    System.out.println("Classifier Accuracy / MacroF1 (test): "
        + String.format(Locale.ROOT, "%.4f / %.4f", manifest.evaluation().classifierAccuracy(), manifest.evaluation().classifierMacroF1()));
    System.out.println("Trend RMSE / R2 (test): INR "
        + String.format(Locale.ROOT, "%.2f / %.4f", manifest.evaluation().trendRmseInr(), manifest.evaluation().trendR2()));
  }

  public static ModelManifest trainAndSerialize(
      Path trainingCsvPath,
      Path bundleOutputPath,
      Path manifestOutputPath) throws IOException {
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> allRows = readTrainingCsv(trainingCsvPath);
    if (allRows.size() < 40) {
      throw new IllegalStateException("Training CSV must contain at least 40 synthetic rows.");
    }

    // Deterministic stratified 80/20 split by opportunityLabel
    Map<String, List<SyntheticMerchantTrainingGenerator.SyntheticRow>> byClass = new LinkedHashMap<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow r : allRows) {
      byClass.computeIfAbsent(r.opportunityLabel(), k -> new ArrayList<>()).add(r);
    }

    Random shuffleRng = new Random(20260417L);
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> trainRows = new ArrayList<>();
    List<SyntheticMerchantTrainingGenerator.SyntheticRow> testRows = new ArrayList<>();
    for (List<SyntheticMerchantTrainingGenerator.SyntheticRow> bucket : byClass.values()) {
      Collections.shuffle(bucket, shuffleRng);
      int splitIdx = Math.max(1, (int) Math.round(bucket.size() * 0.80));
      trainRows.addAll(bucket.subList(0, splitIdx));
      testRows.addAll(bucket.subList(splitIdx, bucket.size()));
    }

    List<double[]> trainVectorsRaw = trainRows.stream()
        .map(SyntheticMerchantTrainingGenerator.SyntheticRow::features)
        .toList();
    FeatureScaler scaler = FeatureScaler.fit(trainVectorsRaw);

    // 1. Train & Evaluate K-Means Clustering (K = 4)
    ClusteringFactory clusteringFactory = new ClusteringFactory();
    List<Example<ClusterID>> trainClusterExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      trainClusterExamples.add(TribuoDatasetHelper.toExample(
          new ClusterID(0),
          scaler.transform(row.features()),
          MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<ClusterID> clusterTrainDs =
        TribuoDatasetHelper.buildDataset("synthetic-cluster-train", clusteringFactory, trainClusterExamples);

    KMeansTrainer kMeansTrainer = new KMeansTrainer(
        4, 30, Distance.EUCLIDEAN, Initialisation.PLUSPLUS, 1, 2026L);
    KMeansModel kMeansModel = kMeansTrainer.train(clusterTrainDs);

    List<double[]> testScaledVectors = new ArrayList<>(testRows.size());
    List<Integer> testClusterIds = new ArrayList<>(testRows.size());
    Map<String, Integer> testClusterDist = new LinkedHashMap<>();
    double kmeansInertia = 0.0;
    Map<Integer, String> clusterSegmentMap = assignSemanticClusterLabels(kMeansModel);

    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      double[] scaled = scaler.transform(row.features());
      testScaledVectors.add(scaled);
      Prediction<ClusterID> pred = kMeansModel.predict(
          TribuoDatasetHelper.toExample(clusteringFactory.getUnknownOutput(), scaled, MerchantFeatures.FEATURE_NAMES));
      int cid = pred.getOutput().getID();
      testClusterIds.add(cid);
      String segName = clusterSegmentMap.getOrDefault(cid, "CLUSTER_" + cid);
      testClusterDist.merge(segName, 1, Integer::sum);

      double[] centroid = centroidToVector(kMeansModel.getCentroids().get(cid));
      double dist = TribuoDatasetHelper.euclideanDistance(scaled, centroid);
      kmeansInertia += dist * dist;
    }
    double kmeansSilhouette = TribuoDatasetHelper.computeSilhouetteScore(testScaledVectors, testClusterIds);

    // 2. Train & Evaluate One-Class SVM Anomaly Detector (fit ONLY on EXPECTED training profiles)
    AnomalyFactory anomalyFactory = new AnomalyFactory();
    List<Example<Event>> anomalyTrainExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      if (!row.anomalousProfile()) {
        anomalyTrainExamples.add(TribuoDatasetHelper.toExample(
            new Event(Event.EventType.EXPECTED),
            scaler.transform(row.features()),
            MerchantFeatures.FEATURE_NAMES));
      }
    }
    MutableDataset<Event> anomalyTrainDs =
        TribuoDatasetHelper.buildDataset("synthetic-anomaly-train", anomalyFactory, anomalyTrainExamples);

    SVMParameters<Event> svmParams = new SVMParameters<>(
        new SVMAnomalyType(SVMAnomalyType.SVMMode.ONE_CLASS), KernelType.RBF);
    svmParams.setNu(0.12);
    svmParams.setGamma(1.0 / MerchantFeatures.FEATURE_NAMES.size());
    LibSVMAnomalyTrainer anomalyTrainer = new LibSVMAnomalyTrainer(svmParams, 2026L);
    Model<Event> anomalyModel = anomalyTrainer.train(anomalyTrainDs);

    List<Example<Event>> anomalyTestExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      Event truth = new Event(row.anomalousProfile() ? Event.EventType.ANOMALOUS : Event.EventType.EXPECTED);
      anomalyTestExamples.add(TribuoDatasetHelper.toExample(
          truth, scaler.transform(row.features()), MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<Event> anomalyTestDs =
        TribuoDatasetHelper.buildDataset("synthetic-anomaly-test", anomalyFactory, anomalyTestExamples);
    AnomalyEvaluation anomalyEval = new AnomalyEvaluator().evaluate(anomalyModel, anomalyTestDs);
    long anomalyFp = anomalyEval.getFalsePositives();
    long anomalyTn = anomalyEval.getTrueNegatives();
    double anomalyFpr = (anomalyFp + anomalyTn) > 0 ? ((double) anomalyFp / (anomalyFp + anomalyTn)) : 0.0;

    // 3. Train & Evaluate Opportunity Classification Model (Logistic / LinearSGD)
    LabelFactory labelFactory = new LabelFactory();
    List<Example<Label>> clsTrainExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      clsTrainExamples.add(TribuoDatasetHelper.toExample(
          new Label(row.opportunityLabel()),
          scaler.transform(row.features()),
          MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<Label> clsTrainDs =
        TribuoDatasetHelper.buildDataset("synthetic-classifier-train", labelFactory, clsTrainExamples);

    LinearSGDTrainer clsTrainer = new LinearSGDTrainer(
        new LogMulticlass(), new AdaGrad(0.25, 0.01), 45, 2026L);
    Model<Label> classifierModel = clsTrainer.train(clsTrainDs);

    List<Example<Label>> clsTestExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      clsTestExamples.add(TribuoDatasetHelper.toExample(
          new Label(row.opportunityLabel()),
          scaler.transform(row.features()),
          MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<Label> clsTestDs =
        TribuoDatasetHelper.buildDataset("synthetic-classifier-test", labelFactory, clsTestExamples);
    LabelEvaluation clsEval = new LabelEvaluator().evaluate(classifierModel, clsTestDs);

    Map<String, Double> perClassF1 = new LinkedHashMap<>();
    for (String clsName : OPPORTUNITY_CLASSES) {
      Label lbl = new Label(clsName);
      double f1 = clsEval.f1(lbl);
      perClassF1.put(clsName, Double.isNaN(f1) ? 0.0 : round4(f1));
    }

    // 4. Train & Evaluate 30-Day Trend Linear Regressor (target in INR thousands for stability)
    RegressionFactory regressionFactory = new RegressionFactory();
    List<Example<Regressor>> regTrainExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : trainRows) {
      regTrainExamples.add(TribuoDatasetHelper.toExample(
          new Regressor(TARGET_DIMENSION, row.target30dVolumeInr() / 1000.0),
          scaler.transform(row.features()),
          MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<Regressor> regTrainDs =
        TribuoDatasetHelper.buildDataset("synthetic-trend-train", regressionFactory, regTrainExamples);

    org.tribuo.regression.sgd.linear.LinearSGDTrainer regTrainer =
        new org.tribuo.regression.sgd.linear.LinearSGDTrainer(
            new SquaredLoss(), new AdaGrad(2.0, 0.01), 150, 1000, 2026L);
    Model<Regressor> trendModel = regTrainer.train(regTrainDs);

    List<Example<Regressor>> regTestExamples = new ArrayList<>();
    for (SyntheticMerchantTrainingGenerator.SyntheticRow row : testRows) {
      regTestExamples.add(TribuoDatasetHelper.toExample(
          new Regressor(TARGET_DIMENSION, row.target30dVolumeInr() / 1000.0),
          scaler.transform(row.features()),
          MerchantFeatures.FEATURE_NAMES));
    }
    MutableDataset<Regressor> regTestDs =
        TribuoDatasetHelper.buildDataset("synthetic-trend-test", regressionFactory, regTestExamples);
    RegressionEvaluation regEval = new RegressionEvaluator().evaluate(trendModel, regTestDs);

    double rmseInr = regEval.averageRMSE() * 1000.0;
    double maeInr = regEval.averageMAE() * 1000.0;
    double r2 = regEval.averageR2();

    ModelManifest manifest = new ModelManifest(
        MODEL_NAME,
        MODEL_VERSION,
        "Oracle Tribuo 4.3.2 (KMeans + OneClassSVM + LogMulticlassSGD + LinearRegressionSGD)",
        Instant.now().toString(),
        SyntheticMerchantTrainingGenerator.DATASET_ORIGIN,
        "classpath:ml/synthetic_merchant_training.csv",
        "All metrics measured strictly on an 80/20 held-out split of synthetic anonymized feature vectors ("
            + allRows.size() + " total). Not evaluated on live Paytm production data.",
        allRows.size(),
        trainRows.size(),
        testRows.size(),
        round2(rmseInr),
        scaler,
        clusterSegmentMap,
        OPPORTUNITY_CLASSES,
        new ModelManifest.EvaluationMetrics(
            round4(kmeansInertia),
            round4(kmeansSilhouette),
            testClusterDist,
            round4(anomalyEval.getPrecision()),
            round4(anomalyEval.getRecall()),
            round4(anomalyEval.getF1()),
            round4(anomalyFpr),
            round4(clsEval.accuracy()),
            round4(clsEval.macroAveragedF1()),
            round4(clsEval.microAveragedF1()),
            perClassF1,
            round2(rmseInr),
            round2(maeInr),
            round4(r2)
        )
    );

    if (bundleOutputPath.getParent() != null) {
      Files.createDirectories(bundleOutputPath.getParent());
    }
    byte[] manifestJsonBytes = MAPPER.writeValueAsBytes(manifest);
    Files.write(manifestOutputPath, manifestJsonBytes);

    try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(bundleOutputPath))) {
      writeZipEntry(zos, "manifest.json", manifestJsonBytes);
      writeZipEntry(zos, "kmeans.tribuo", serializeTribuoModel(kMeansModel));
      writeZipEntry(zos, "anomaly.tribuo", serializeTribuoModel(anomalyModel));
      writeZipEntry(zos, "classifier.tribuo", serializeTribuoModel(classifierModel));
      writeZipEntry(zos, "trend.tribuo", serializeTribuoModel(trendModel));
    }

    return manifest;
  }

  private static Map<Integer, String> assignSemanticClusterLabels(KMeansModel kMeansModel) {
    List<List<Feature>> centroids = kMeansModel.getCentroids();
    Map<Integer, Map<String, Double>> centroidMaps = new LinkedHashMap<>();
    for (int i = 0; i < centroids.size(); i++) {
      Map<String, Double> fm = new HashMap<>();
      for (Feature f : centroids.get(i)) {
        fm.put(f.getName(), f.getValue());
      }
      centroidMaps.put(i, fm);
    }

    Set<Integer> unassigned = new HashSet<>(centroidMaps.keySet());
    Map<Integer, String> assigned = new LinkedHashMap<>();

    // Match highest risk/ticket cluster -> HIGH_TICKET_AT_RISK
    Integer highTicketCluster = unassigned.stream().max((a, b) -> Double.compare(
        centroidScore(centroidMaps.get(a), "avg_ticket_inr", "high_ticket_over_2k_share", "failed_share"),
        centroidScore(centroidMaps.get(b), "avg_ticket_inr", "high_ticket_over_2k_share", "failed_share")
    )).orElse(0);
    assigned.put(highTicketCluster, "HIGH_TICKET_AT_RISK");
    unassigned.remove(highTicketCluster);

    // Match settlement strained cluster -> SETTLEMENT_STRAINED
    if (!unassigned.isEmpty()) {
      Integer settleCluster = unassigned.stream().max((a, b) -> Double.compare(
          centroidScore(centroidMaps.get(a), "avg_settlement_delay_hours", "pending_settlement_inr"),
          centroidScore(centroidMaps.get(b), "avg_settlement_delay_hours", "pending_settlement_inr")
      )).orElse(unassigned.iterator().next());
      assigned.put(settleCluster, "SETTLEMENT_STRAINED");
      unassigned.remove(settleCluster);
    }

    // Match highest UPI share & repeat customer cluster -> HEALTHY_UPI_CORE
    if (!unassigned.isEmpty()) {
      Integer healthyCluster = unassigned.stream().max((a, b) -> Double.compare(
          centroidScore(centroidMaps.get(a), "upi_count_share", "repeat_customer_frequency"),
          centroidScore(centroidMaps.get(b), "upi_count_share", "repeat_customer_frequency")
      )).orElse(unassigned.iterator().next());
      assigned.put(healthyCluster, "HEALTHY_UPI_CORE");
      unassigned.remove(healthyCluster);
    }

    // Remaining cluster -> MIXED_METHOD_GROWTH
    for (Integer remaining : unassigned) {
      assigned.put(remaining, "MIXED_METHOD_GROWTH");
    }
    return assigned;
  }

  private static double centroidScore(Map<String, Double> fm, String... keys) {
    double sum = 0.0;
    for (String k : keys) {
      sum += fm.getOrDefault(k, 0.0);
    }
    return sum;
  }

  private static double[] centroidToVector(List<Feature> centroidFeatures) {
    Map<String, Double> map = new HashMap<>();
    for (Feature f : centroidFeatures) {
      map.put(f.getName(), f.getValue());
    }
    double[] vec = new double[MerchantFeatures.FEATURE_NAMES.size()];
    for (int i = 0; i < MerchantFeatures.FEATURE_NAMES.size(); i++) {
      vec[i] = map.getOrDefault(MerchantFeatures.FEATURE_NAMES.get(i), 0.0);
    }
    return vec;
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
