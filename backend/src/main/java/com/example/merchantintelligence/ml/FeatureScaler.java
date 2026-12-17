package com.example.merchantintelligence.ml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Z-score feature scaler fitted strictly on the training split and serialized inside
 * the model bundle so inference uses exact training statistics without data leakage.
 */
public record FeatureScaler(
    List<String> featureNames,
    double[] means,
    double[] stds
) {

  public static FeatureScaler fit(List<double[]> rows) {
    if (rows == null || rows.isEmpty()) {
      throw new IllegalArgumentException("Cannot fit FeatureScaler on empty training data.");
    }
    int dim = rows.get(0).length;
    double[] means = new double[dim];
    double[] stds = new double[dim];

    for (double[] row : rows) {
      for (int j = 0; j < dim; j++) {
        means[j] += row[j];
      }
    }
    for (int j = 0; j < dim; j++) {
      means[j] /= rows.size();
    }

    for (double[] row : rows) {
      for (int j = 0; j < dim; j++) {
        double diff = row[j] - means[j];
        stds[j] += diff * diff;
      }
    }
    for (int j = 0; j < dim; j++) {
      double variance = stds[j] / Math.max(1, rows.size());
      double std = Math.sqrt(variance);
      stds[j] = std > 1e-6 ? std : 1.0;
    }

    return new FeatureScaler(MerchantFeatures.FEATURE_NAMES, means, stds);
  }

  public double[] transform(double[] raw) {
    double[] scaled = new double[raw.length];
    for (int j = 0; j < raw.length; j++) {
      double z = (raw[j] - means[j]) / stds[j];
      scaled[j] = Math.max(-6.0, Math.min(6.0, z));
    }
    return scaled;
  }

  public Map<String, Double> topZScoreDrivers(double[] raw, int limit) {
    double[] scaled = transform(raw);
    List<Map.Entry<String, Double>> entries = new ArrayList<>(scaled.length);
    for (int j = 0; j < scaled.length && j < featureNames.size(); j++) {
      entries.add(Map.entry(featureNames.get(j), Math.round(scaled[j] * 100.0) / 100.0));
    }
    entries.sort((a, b) -> Double.compare(Math.abs(b.getValue()), Math.abs(a.getValue())));
    Map<String, Double> result = new LinkedHashMap<>();
    for (int i = 0; i < Math.min(limit, entries.size()); i++) {
      result.put(entries.get(i).getKey(), entries.get(i).getValue());
    }
    return result;
  }
}
