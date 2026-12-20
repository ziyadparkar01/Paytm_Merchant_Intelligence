package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.ml.SyntheticMerchantTrainingGenerator.SyntheticRow;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.zip.ZipFile;
import org.tribuo.Model;
import org.tribuo.regression.Regressor;

/**
 * Read-only replay of the trainer's synthetic holdout. From backend/ run
 * mvn -o compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java -Dexec.mainClass=com.example.merchantintelligence.ml.ForecastBaselineBenchmark
 * (optional -Dexec.args=path/to/ml). No generation, fitting or calibration.
 */
public final class ForecastBaselineBenchmark {
  private ForecastBaselineBenchmark() {}

  record Errors(double maeInr, double rmseInr, double mapePct) {}
  record Split(int train, int calibration, List<SyntheticRow> test) {}
  record Result(String version, long seed, int train, int calibration, int test,
                Errors model, Errors prior, int modelCloser, int priorCloser) {}

  public static void main(String[] args) throws IOException {
    Result r = run(Path.of(args.length == 0 ? "src/main/resources/ml" : args[0]));
    System.out.printf(Locale.ROOT,
        "Synthetic holdout only, v%s, split seed %d, train/calibration/test %d/%d/%d%n"
            + "30-day successful volume (synthetic targets floored at INR 5000). No real-world impact inference.%n",
        r.version(), r.seed(), r.train(), r.calibration(), r.test());
    printErrors("Serialized ML", r.model());
    printErrors("Prior volume scaled to 30 days", r.prior());
    System.out.printf(Locale.ROOT, "Lower absolute error on paired rows: ML %d, prior %d, tied %d%n",
        r.modelCloser(), r.priorCloser(), r.test() - r.modelCloser() - r.priorCloser());
  }

  private static void printErrors(String name, Errors e) {
    System.out.printf(Locale.ROOT, "%s: MAE INR %.2f, RMSE INR %.2f, MAPE %.2f%%%n",
        name, e.maeInr(), e.rmseInr(), e.mapePct());
  }

  static Result run(Path dir) throws IOException {
    var rows = MerchantModelTrainer.readTrainingCsv(dir.resolve("synthetic_merchant_training.csv"));
    Path bundle = dir.resolve("merchant-copilot-models-v" + MerchantModelTrainer.MODEL_VERSION + ".bin");
    ModelManifest manifest;
    Model<Regressor> trend;
    try (var zip = new ZipFile(bundle.toFile())) {
      manifest = new ObjectMapper().readValue(zip.getInputStream(zip.getEntry("manifest.json")), ModelManifest.class);
      trend = Model.deserializeFromStream(zip.getInputStream(zip.getEntry("trend.tribuo"))).castModel(Regressor.class);
    }
    var config = manifest.trainingConfig();
    var split = split(rows, config.splitSeed());
    var test = split.test();
    if (rows.size() != manifest.totalSyntheticSamples() || test.size() != manifest.testSampleCount()
        || split.train() != manifest.trainSampleCount() || split.calibration() != config.calibrationSampleCount()
        || test.isEmpty() || !manifest.scaler().featureNames().equals(MerchantFeatures.FEATURE_NAMES)) {
      throw new IllegalStateException("CSV split or feature schema differs from the bundled manifest.");
    }

    var scaler = manifest.scaler();
    var names = scaler.resolvedModelFeatureNames();
    // Already scaled by MerchantFeatureExtractor using history alone, before the target window.
    int monthly = MerchantFeatures.FEATURE_NAMES.indexOf("monthly_digital_volume_inr");
    var ml = new ErrorTotals();
    var prior = new ErrorTotals();
    int modelCloser = 0;
    int priorCloser = 0;
    for (SyntheticRow row : test) {
      double prediction = MerchantModelTrainer.predictTrendInr(trend, row.features(), scaler, names);
      double modelError = ml.add(prediction, row.target30dVolumeInr());
      double priorError = prior.add(row.features()[monthly], row.target30dVolumeInr());
      if (modelError < priorError) modelCloser++;
      if (priorError < modelError) priorCloser++;
    }

    Errors measured = ml.mean(test.size());
    var recorded = manifest.evaluation();
    if (Math.abs(measured.maeInr() - recorded.trendMaeInr()) > 0.005
        || Math.abs(measured.rmseInr() - recorded.trendRmseInr()) > 0.005
        || Math.abs(measured.mapePct() - recorded.trendMapePct()) > 0.005) {
      throw new IllegalStateException("Serialized model errors do not reproduce the bundled test metrics.");
    }
    return new Result(manifest.modelVersion(), config.splitSeed(), split.train(),
        split.calibration(), test.size(), measured, prior.mean(test.size()), modelCloser, priorCloser);
  }

  // Mirror MerchantModelTrainer.trainAndSerialize: first-seen label order and one shared RNG matter.
  static Split split(List<SyntheticRow> rows, long seed) {
    var ids = new HashSet<String>();
    var buckets = new LinkedHashMap<String, List<SyntheticRow>>();
    for (var row : rows) {
      if (!ids.add(row.syntheticMerchantId())) {
        throw new IllegalArgumentException("Duplicate synthetic merchant in split.");
      }
      buckets.computeIfAbsent(row.opportunityLabel(), key -> new ArrayList<>()).add(row);
    }
    var rng = new Random(seed);
    int train = 0;
    int calibration = 0;
    var test = new ArrayList<SyntheticRow>();
    for (var bucket : buckets.values()) {
      Collections.shuffle(bucket, rng);
      int n = bucket.size();
      int trainEnd = Math.max(1, (int) Math.round(n * 0.60));
      int calEnd = Math.min(n, Math.max(trainEnd + 1, (int) Math.round(n * 0.80)));
      train += trainEnd;
      calibration += calEnd - trainEnd;
      test.addAll(bucket.subList(calEnd, n));
    }
    return new Split(train, calibration, test);
  }

  private static final class ErrorTotals {
    private double absolute;
    private double squared;
    private double relative;

    double add(double estimate, double actual) {
      if (!Double.isFinite(estimate) || !Double.isFinite(actual) || actual <= 0) {
        throw new IllegalArgumentException("Expected finite estimates and positive synthetic targets.");
      }
      double error = Math.abs(estimate - actual);
      absolute += error;
      squared += error * error;
      relative += error / actual;
      return error;
    }

    Errors mean(int count) {
      return new Errors(absolute / count, Math.sqrt(squared / count), 100 * relative / count);
    }
  }
}
