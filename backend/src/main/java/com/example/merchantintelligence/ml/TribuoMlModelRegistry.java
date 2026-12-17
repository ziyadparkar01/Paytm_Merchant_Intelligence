package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.service.DecisionThresholds;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.tribuo.Feature;
import org.tribuo.Model;
import org.tribuo.Prediction;
import org.tribuo.anomaly.Event;
import org.tribuo.classification.Label;
import org.tribuo.clustering.ClusterID;
import org.tribuo.clustering.kmeans.KMeansModel;
import org.tribuo.regression.Regressor;

/**
 * Loads the serialized Tribuo ML ensemble bundle at startup and executes calibrated
 * inference strictly from the loaded artifacts with clear separation between
 * Out-of-Distribution / support gating and validated behavioral anomaly detection.
 */
@Component
public class TribuoMlModelRegistry implements MlModelRegistry {

  private static final Logger log = LoggerFactory.getLogger(TribuoMlModelRegistry.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final int MIN_TRANSACTIONS_REQUIRED = DecisionThresholds.MIN_TXNS_FOR_INFERENCE;
  private static final int MIN_DAYS_REQUIRED = DecisionThresholds.MIN_DAYS_FOR_INFERENCE;

  private final ResourceLoader resourceLoader;
  private final String modelPath;

  private volatile RegistryStatus status = RegistryStatus.MISSING;
  private volatile String lastError = "Model bundle not yet loaded.";
  private volatile LoadedBundle loadedBundle;

  private record LoadedBundle(
      ModelManifest manifest,
      KMeansModel kMeansModel,
      Model<Event> anomalyModel,
      Model<Label> classifierModel,
      Model<Regressor> trendModel
  ) {
  }

  public TribuoMlModelRegistry(
      ResourceLoader resourceLoader,
      @Value("${app.ml.model-path:classpath:ml/merchant-copilot-models-v2.1.0.bin}") String modelPath) {
    this.resourceLoader = resourceLoader;
    this.modelPath = modelPath == null ? "" : modelPath.trim();
  }

  @PostConstruct
  @Override
  public void reload() {
    this.loadedBundle = null;
    if (modelPath.isBlank()) {
      this.status = RegistryStatus.MISSING;
      this.lastError = "app.ml.model-path is not configured.";
      return;
    }

    Resource resource = resourceLoader.getResource(modelPath);
    if (!resource.exists()) {
      this.status = RegistryStatus.MISSING;
      this.lastError = "Serialized ML model bundle not found at " + modelPath;
      log.warn("ML model bundle missing at {}. AI Copilot analysis will fail with HTTP 503.", modelPath);
      return;
    }

    try (InputStream is = resource.getInputStream()) {
      this.loadedBundle = readBundle(is);
      this.status = RegistryStatus.READY;
      this.lastError = "";
      log.info("Loaded {} v{} from {} ({} train / {} test samples).",
          loadedBundle.manifest().modelName(),
          loadedBundle.manifest().modelVersion(),
          modelPath,
          loadedBundle.manifest().trainSampleCount(),
          loadedBundle.manifest().testSampleCount());
    } catch (Exception ex) {
      this.loadedBundle = null;
      this.status = RegistryStatus.CORRUPT;
      this.lastError = "Failed to load/deserialize ML model bundle from " + modelPath + ": " + ex.getMessage();
      log.error("Corrupted ML model bundle at {}: {}", modelPath, ex.getMessage());
    }
  }

  @Override
  public boolean isReady() {
    return status == RegistryStatus.READY && loadedBundle != null;
  }

  @Override
  public RegistryStatus getStatus() {
    return status;
  }

  @Override
  public String getModelPath() {
    return modelPath;
  }

  @Override
  public Optional<ModelManifest> getManifest() {
    LoadedBundle b = loadedBundle;
    return b == null ? Optional.empty() : Optional.of(b.manifest());
  }

  @Override
  public String getLastError() {
    return lastError;
  }

  @Override
  public MlPrediction predict(MerchantFeatures features) {
    LoadedBundle bundle = loadedBundle;
    if (status != RegistryStatus.READY || bundle == null) {
      throw new AiCoreUnavailableException(
          "Central Java ML models are unavailable (" + status + "): " + lastError);
    }
    if (features == null) {
      throw new IllegalArgumentException("MerchantFeatures cannot be null.");
    }

    ModelManifest manifest = bundle.manifest();
    ModelManifest.TrainingConfig cfg = manifest.trainingConfig();
    double temperature = cfg != null && cfg.calibrationTemperature() > 0.0 ? cfg.calibrationTemperature() : 1.0;
    double distP95 = cfg != null && cfg.clusterDistanceP95() > 0.0 ? cfg.clusterDistanceP95() : 4.5;
    double distP99 = cfg != null && cfg.clusterDistanceP99() > 0.0 ? cfg.clusterDistanceP99() : 6.0;
    double maxValidZ = cfg != null && cfg.maxValidOutlierZ() > 0.0
        ? cfg.maxValidOutlierZ() : DecisionThresholds.MAX_VALID_Z_DEFAULT;
    double minValidConf = cfg != null && cfg.minValidConfidence() > 0.0
        ? cfg.minValidConfidence() : DecisionThresholds.MIN_CONF_DEFAULT;
    double minMargin = cfg != null && cfg.minProbabilityMargin() > 0.0
        ? cfg.minProbabilityMargin() : DecisionThresholds.MIN_MARGIN_DEFAULT;
    double svmThreshold = cfg != null ? cfg.svmDecisionThreshold() : 0.0;
    double conformalBaseQ = cfg != null && cfg.conformalLogResidualQ80() > 0.0 ? cfg.conformalLogResidualQ80() : 0.30;

    String nowIso = Instant.now().toString();

    // Gate 1: Insufficient transaction history or zero/invalid volume
    List<String> insufficientReasons = new ArrayList<>();
    if (features.transactionCount() < MIN_TRANSACTIONS_REQUIRED) {
      insufficientReasons.add("Only " + features.transactionCount()
          + " valid transaction(s); at least " + MIN_TRANSACTIONS_REQUIRED + " are required for ML inference.");
    }
    if (features.observedDays() < MIN_DAYS_REQUIRED) {
      insufficientReasons.add("Observed window spans only " + features.observedDays()
          + " day(s); at least " + MIN_DAYS_REQUIRED + " days are needed.");
    }
    if (features.totalVolumeInr() <= 0.0) {
      insufficientReasons.add("Successful payment volume is ₹0; cannot estimate growth or opportunity reliably.");
    }
    if (!insufficientReasons.isEmpty()) {
      return new MlPrediction(
          -1,
          "INSUFFICIENT_DATA",
          0.0,
          false,
          0.0,
          "INSUFFICIENT_DATA",
          0.0,
          Map.of(),
          0.0,
          0.0,
          0.0,
          Map.of(),
          manifest.modelName(),
          manifest.modelVersion(),
          manifest.trainedAtIso(),
          nowIso,
          PredictionReliability.INSUFFICIENT_DATA,
          insufficientReasons,
          0.0,
          0.0,
          0.0,
          true
      );
    }

    FeatureScaler scaler = manifest.scaler();
    List<String> modelFeatureNames = scaler.resolvedModelFeatureNames();
    List<String> clusterFeatureNames = scaler.resolvedClusterFeatureNames();
    double[] raw = features.toVector();
    double[] modelVec = scaler.transformModelFeatures(raw);
    double[] clusterVec = scaler.transformClusterFeatures(raw);
    double maxOutlierZ = scaler.maxAbsUnclippedModelZScore(raw);

    // 1. 8-Feature Orthogonal K-Means Segmentation
    Prediction<ClusterID> clusterPred = bundle.kMeansModel().predict(
        TribuoDatasetHelper.toExample(new ClusterID(ClusterID.UNASSIGNED), clusterVec, clusterFeatureNames));
    int clusterId = clusterPred.getOutput().getID();
    String segment = manifest.clusterSegmentMap().getOrDefault(clusterId, "SEGMENT_" + clusterId);
    double clusterDist = distanceToCentroid(bundle.kMeansModel(), clusterId, clusterVec, clusterFeatureNames);

    // 2. Calibrated-Threshold One-Class SVM Anomaly Score
    Prediction<Event> anomalyPred = bundle.anomalyModel().predict(
        TribuoDatasetHelper.toExample(new Event(Event.EventType.UNKNOWN), modelVec, modelFeatureNames));
    double rawAnomalyScore = anomalyPred.getOutput().getScore();
    double anomalyScore = Double.isFinite(rawAnomalyScore) ? rawAnomalyScore : 0.0;
    boolean rawSvmAnomalous = anomalyScore < svmThreshold;

    // 3. Regularized Logistic SGD Classification + Temperature Calibration
    Prediction<Label> clsPred = bundle.classifierModel().predict(
        TribuoDatasetHelper.toExample(new Label(Label.UNKNOWN), modelVec, modelFeatureNames));
    String opportunityType = clsPred.getOutput().getLabel();
    Map<String, Double> rawProbs = new LinkedHashMap<>();
    clsPred.getOutputScores().forEach((k, v) -> {
      double s = v.getScore();
      rawProbs.put(k, Double.isFinite(s) ? s : 0.0);
    });
    Map<String, Double> calibratedProbs = MerchantModelTrainer.applyTemperatureScaling(rawProbs, temperature);

    double rawMaxProb = rawProbs.getOrDefault(opportunityType, 0.0);
    List<Double> sortedProbs = calibratedProbs.values().stream()
        .sorted(Comparator.reverseOrder())
        .toList();
    double top1 = sortedProbs.isEmpty() ? 0.0 : sortedProbs.get(0);
    double top2 = sortedProbs.size() > 1 ? sortedProbs.get(1) : 0.0;
    double margin = Math.max(0.0, top1 - top2);

    // 4. Huber Log-Scale Trend Regression + Locally Weighted Conformal Prediction Interval
    double projected30d = MerchantModelTrainer.predictTrendInr(
        bundle.trendModel(), raw, scaler, modelFeatureNames);
    double diffScale = MerchantModelTrainer.forecastDifficultyScale(raw);
    double halfWidthLog = conformalBaseQ * diffScale;
    double lowerInr = projected30d * Math.exp(-halfWidthLog);
    double upperInr = projected30d * Math.exp(halfWidthLog);

    Map<String, Double> zDrivers = scaler.topZScoreDrivers(raw, 4);

    // Separate OOD / support gating from validated behavioral anomaly detection
    List<String> reliabilityReasons = new ArrayList<>();
    PredictionReliability reliability;
    boolean outOfDistribution = maxOutlierZ > maxValidZ || clusterDist > distP99;
    boolean validatedBehavioralAnomaly;

    if (outOfDistribution) {
      reliability = PredictionReliability.UNSUPPORTED_PROFILE;
      segment = "OUT_OF_DISTRIBUTION";
      // OOD points lie outside training density; do not conflate OOD with a behavioral anomaly verdict
      validatedBehavioralAnomaly = false;
      if (maxOutlierZ > maxValidZ) {
        reliabilityReasons.add(String.format(Locale.ROOT,
            "Out-of-distribution feature deviation (max |z|=%.2f exceeds training support %.1f).",
            maxOutlierZ, maxValidZ));
      }
      if (clusterDist > distP99) {
        reliabilityReasons.add(String.format(Locale.ROOT,
            "Nearest cluster distance %.2f exceeds 99th-percentile training boundary (%.2f).",
            clusterDist, distP99));
      }
    } else {
      validatedBehavioralAnomaly = rawSvmAnomalous;
      if (features.transactionCount() < DecisionThresholds.HEALTHY_MIN_TXNS
          || features.observedDays() < DecisionThresholds.HEALTHY_MIN_DAYS) {
        reliabilityReasons.add(String.format(Locale.ROOT,
            "Short or sparse ledger (%d txns across %d days); treat trend and recommendations as advisory.",
            features.transactionCount(), features.observedDays()));
      }
      if (!Double.isFinite(top1) || top1 < minValidConf || margin < minMargin) {
        reliabilityReasons.add(String.format(Locale.ROOT,
            "Borderline class separation (calibrated prob=%.1f%%, top-2 margin=%.1f%%).",
            top1 * 100.0, margin * 100.0));
      }
      if (clusterDist > distP95) {
        reliabilityReasons.add(String.format(Locale.ROOT,
            "Merchant profile lies near the outer training boundary (distance=%.2f > P95 %.2f).",
            clusterDist, distP95));
      }
      if (features.missingTimestampCount() > features.transactionCount() * 0.30) {
        reliabilityReasons.add("Over 30% of transactions lacked valid timestamps; growth rate accuracy is degraded.");
      }
      if ("SETTLEMENT_RECONCILIATION_OPT".equals(opportunityType) && !features.settlementDataObserved()) {
        reliabilityReasons.add("CSV/ledger omitted settledAt timestamps; settlement delay relies on neutral defaults.");
      }
      if (features.invalidAmountCount() > 0) {
        reliabilityReasons.add(features.invalidAmountCount()
            + " malformed/non-positive amount row(s) excluded prior to feature extraction.");
      }
      if (features.duplicateTransactionCount() > 0) {
        reliabilityReasons.add(features.duplicateTransactionCount()
            + " potential duplicate transaction record(s) detected in batch.");
      }
      reliability = reliabilityReasons.isEmpty()
          ? PredictionReliability.VALID
          : PredictionReliability.LOW_CONFIDENCE;
    }

    return new MlPrediction(
        clusterId,
        segment,
        round3(clusterDist),
        validatedBehavioralAnomaly,
        round4(anomalyScore),
        opportunityType,
        round4(top1),
        calibratedProbs,
        round2(projected30d),
        round2(lowerInr),
        round2(upperInr),
        zDrivers,
        manifest.modelName(),
        manifest.modelVersion(),
        manifest.trainedAtIso(),
        nowIso,
        reliability,
        reliabilityReasons,
        round4(rawMaxProb),
        round4(margin),
        round3(maxOutlierZ),
        outOfDistribution
    );
  }

  private double distanceToCentroid(
      KMeansModel model,
      int clusterId,
      double[] clusterVec,
      List<String> clusterFeatureNames) {
    List<List<Feature>> centroids = model.getCentroids();
    if (clusterId < 0 || clusterId >= centroids.size()) {
      return 0.0;
    }
    Map<String, Double> map = new HashMap<>();
    for (Feature f : centroids.get(clusterId)) {
      map.put(f.getName(), f.getValue());
    }
    double[] cVec = new double[clusterFeatureNames.size()];
    for (int i = 0; i < clusterFeatureNames.size(); i++) {
      cVec[i] = map.getOrDefault(clusterFeatureNames.get(i), 0.0);
    }
    return TribuoDatasetHelper.euclideanDistance(clusterVec, cVec);
  }

  private LoadedBundle readBundle(InputStream stream) throws IOException {
    Map<String, byte[]> entries = new HashMap<>();
    try (ZipInputStream zis = new ZipInputStream(stream)) {
      ZipEntry entry;
      while ((entry = zis.getNextEntry()) != null) {
        entries.put(entry.getName(), zis.readAllBytes());
        zis.closeEntry();
      }
    }

    byte[] manifestBytes = requireEntry(entries, "manifest.json");
    ModelManifest manifest = MAPPER.readValue(manifestBytes, ModelManifest.class);

    KMeansModel kMeans = deserializeCast(
        requireEntry(entries, "kmeans.tribuo"), KMeansModel.class);
    Model<Event> anomaly = Model.deserializeFromStream(
        new ByteArrayInputStream(requireEntry(entries, "anomaly.tribuo"))).castModel(Event.class);
    Model<Label> classifier = Model.deserializeFromStream(
        new ByteArrayInputStream(requireEntry(entries, "classifier.tribuo"))).castModel(Label.class);
    Model<Regressor> trend = Model.deserializeFromStream(
        new ByteArrayInputStream(requireEntry(entries, "trend.tribuo"))).castModel(Regressor.class);

    return new LoadedBundle(manifest, kMeans, anomaly, classifier, trend);
  }

  private byte[] requireEntry(Map<String, byte[]> entries, String name) throws IOException {
    byte[] data = entries.get(name);
    if (data == null || data.length == 0) {
      throw new IOException("Missing required model artifact entry: " + name);
    }
    return data;
  }

  private <T> T deserializeCast(byte[] bytes, Class<T> target) throws IOException {
    Model<?> loaded = Model.deserializeFromStream(new ByteArrayInputStream(bytes));
    if (!target.isInstance(loaded)) {
      throw new IOException("Unexpected model class " + loaded.getClass().getName()
          + "; expected " + target.getName());
    }
    return target.cast(loaded);
  }

  private static double round2(double v) {
    return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
  }

  private static double round3(double v) {
    return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
  }

  private static double round4(double v) {
    return Double.isFinite(v) ? Math.round(v * 10000.0) / 10000.0 : 0.0;
  }
}
