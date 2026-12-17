package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Loads the serialized Tribuo ML ensemble bundle at startup and executes live
 * inference strictly from the loaded artifacts. If the bundle is missing or corrupt,
 * marks status unavailable and throws AiCoreUnavailableException (HTTP 503) rather
 * than falling back to hardcoded heuristics.
 */
@Component
public class TribuoMlModelRegistry implements MlModelRegistry {

  private static final Logger log = LoggerFactory.getLogger(TribuoMlModelRegistry.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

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
      @Value("${app.ml.model-path:classpath:ml/merchant-copilot-models-v1.0.0.bin}") String modelPath) {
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

    ModelManifest manifest = bundle.manifest();
    double[] raw = features.toVector();
    double[] scaled = manifest.scaler().transform(raw);

    // 1. K-Means Merchant Segmentation
    Prediction<ClusterID> clusterPred = bundle.kMeansModel().predict(
        TribuoDatasetHelper.toExample(new ClusterID(ClusterID.UNASSIGNED), scaled, MerchantFeatures.FEATURE_NAMES));
    int clusterId = clusterPred.getOutput().getID();
    String segment = manifest.clusterSegmentMap().getOrDefault(clusterId, "CLUSTER_" + clusterId);
    double clusterDist = distanceToCentroid(bundle.kMeansModel(), clusterId, scaled);

    // 2. One-Class SVM Anomaly Detection
    Prediction<Event> anomalyPred = bundle.anomalyModel().predict(
        TribuoDatasetHelper.toExample(new Event(Event.EventType.UNKNOWN), scaled, MerchantFeatures.FEATURE_NAMES));
    boolean isAnomalous = anomalyPred.getOutput().getType() == Event.EventType.ANOMALOUS;
    double anomalyScore = anomalyPred.getOutput().getScore();

    // 3. Logistic Regression / LinearSGD Opportunity Classification
    Prediction<Label> clsPred = bundle.classifierModel().predict(
        TribuoDatasetHelper.toExample(new Label(Label.UNKNOWN), scaled, MerchantFeatures.FEATURE_NAMES));
    String opportunityType = clsPred.getOutput().getLabel();
    Map<String, Double> probabilities = new LinkedHashMap<>();
    clsPred.getOutputScores().forEach((labelKey, labelVal) ->
        probabilities.put(labelKey, Math.round(labelVal.getScore() * 10000.0) / 10000.0));
    double confidence = probabilities.getOrDefault(opportunityType, clsPred.getOutput().getScore());
    if (Double.isNaN(confidence) || confidence <= 0.0) {
      confidence = 0.5;
    }

    // 4. LinearSGD 30-Day Trend Regression + Empirical Uncertainty Band
    Prediction<Regressor> trendPred = bundle.trendModel().predict(
        TribuoDatasetHelper.toExample(
            new Regressor(MerchantModelTrainer.TARGET_DIMENSION, Double.NaN),
            scaled,
            MerchantFeatures.FEATURE_NAMES));
    double rawTrendInr = Math.max(0.0, trendPred.getOutput().getValues()[0] * 1000.0);
    double halfBandInr = Math.max(5000.0, manifest.trendResidualStdInr() * 1.28);
    double lowerInr = Math.max(0.0, rawTrendInr - halfBandInr);
    double upperInr = rawTrendInr + halfBandInr;

    Map<String, Double> zDrivers = manifest.scaler().topZScoreDrivers(raw, 4);

    return new MlPrediction(
        clusterId,
        segment,
        Math.round(clusterDist * 1000.0) / 1000.0,
        isAnomalous,
        Math.round(anomalyScore * 10000.0) / 10000.0,
        opportunityType,
        Math.round(confidence * 10000.0) / 10000.0,
        probabilities,
        Math.round(rawTrendInr * 100.0) / 100.0,
        Math.round(lowerInr * 100.0) / 100.0,
        Math.round(upperInr * 100.0) / 100.0,
        zDrivers,
        manifest.modelName(),
        manifest.modelVersion(),
        manifest.trainedAtIso(),
        Instant.now().toString()
    );
  }

  private double distanceToCentroid(KMeansModel model, int clusterId, double[] scaled) {
    List<List<Feature>> centroids = model.getCentroids();
    if (clusterId < 0 || clusterId >= centroids.size()) {
      return 0.0;
    }
    Map<String, Double> map = new HashMap<>();
    for (Feature f : centroids.get(clusterId)) {
      map.put(f.getName(), f.getValue());
    }
    double[] cVec = new double[MerchantFeatures.FEATURE_NAMES.size()];
    for (int i = 0; i < MerchantFeatures.FEATURE_NAMES.size(); i++) {
      cVec[i] = map.getOrDefault(MerchantFeatures.FEATURE_NAMES.get(i), 0.0);
    }
    return TribuoDatasetHelper.euclideanDistance(scaled, cVec);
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
}
