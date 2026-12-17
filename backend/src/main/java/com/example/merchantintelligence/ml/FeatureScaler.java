package com.example.merchantintelligence.ml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unified feature preprocessor & z-score scaler fitted strictly on the training split.
 * Applies consistent log1p compression on right-skewed monetary/count magnitudes before
 * z-score normalization, provides a 14-feature non-collinear projection for supervised
 * & density models and an 8-feature orthogonal projection for K-Means stability.
 */
public record FeatureScaler(
    List<String> featureNames,
    double[] means,
    double[] stds,
    Set<Integer> logTransformIndices,
    List<Integer> modelFeatureIndices,
    List<Integer> clusterFeatureIndices
) {

  private static final Set<Integer> DEFAULT_LOG_INDICES = Set.of(0, 1, 2, 6, 7, 8, 13, 14);

  // Drop index 0 (total_volume_inr, collinear with monthly_digital_volume_inr)
  // and index 5 (card_other_share = 1 - upi_count_share) from supervised/SVM feature vectors
  private static final List<Integer> DEFAULT_MODEL_INDICES = List.of(
      1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15
  );

  // 8 orthogonal dimensions for stable K-Means segmentation:
  // monthly_digital_volume_inr(1), upi_count_share(3), avg_ticket_inr(6),
  // high_ticket_over_2k_share(9), failed_share(10), recent_growth_rate(12),
  // avg_settlement_delay_hours(13), pending_settlement_inr(14)
  private static final List<Integer> DEFAULT_CLUSTER_INDICES = List.of(
      1, 3, 6, 9, 10, 12, 13, 14
  );

  public static final List<String> MODEL_FEATURE_NAMES = DEFAULT_MODEL_INDICES.stream()
      .map(MerchantFeatures.FEATURE_NAMES::get)
      .toList();

  public static final List<String> CLUSTER_FEATURE_NAMES = DEFAULT_CLUSTER_INDICES.stream()
      .map(MerchantFeatures.FEATURE_NAMES::get)
      .toList();

  public FeatureScaler(List<String> featureNames, double[] means, double[] stds) {
    this(featureNames, means, stds, DEFAULT_LOG_INDICES, DEFAULT_MODEL_INDICES, DEFAULT_CLUSTER_INDICES);
  }

  public static FeatureScaler fit(List<double[]> rows) {
    if (rows == null || rows.isEmpty()) {
      throw new IllegalArgumentException("Cannot fit FeatureScaler on empty training data.");
    }
    int dim = rows.get(0).length;
    double[] means = new double[dim];
    double[] stds = new double[dim];

    List<double[]> transformed = new ArrayList<>(rows.size());
    for (double[] raw : rows) {
      transformed.add(applyMonotonicTransform(raw, DEFAULT_LOG_INDICES, null));
    }

    for (double[] row : transformed) {
      for (int j = 0; j < dim; j++) {
        means[j] += row[j];
      }
    }
    for (int j = 0; j < dim; j++) {
      means[j] /= transformed.size();
    }

    for (double[] row : transformed) {
      for (int j = 0; j < dim; j++) {
        double diff = row[j] - means[j];
        stds[j] += diff * diff;
      }
    }
    for (int j = 0; j < dim; j++) {
      double variance = stds[j] / Math.max(1, transformed.size());
      double std = Math.sqrt(variance);
      stds[j] = std > 1e-6 ? std : 1.0;
    }

    return new FeatureScaler(
        MerchantFeatures.FEATURE_NAMES,
        means,
        stds,
        DEFAULT_LOG_INDICES,
        DEFAULT_MODEL_INDICES,
        DEFAULT_CLUSTER_INDICES
    );
  }

  public double[] transformUnclipped(double[] raw) {
    Set<Integer> logIdx = logTransformIndices != null ? logTransformIndices : DEFAULT_LOG_INDICES;
    double[] pre = applyMonotonicTransform(raw, logIdx, means);
    double[] z = new double[pre.length];
    for (int j = 0; j < pre.length; j++) {
      z[j] = (pre[j] - means[j]) / stds[j];
    }
    return z;
  }

  public double[] transform(double[] raw) {
    double[] unclipped = transformUnclipped(raw);
    double[] clipped = new double[unclipped.length];
    for (int j = 0; j < unclipped.length; j++) {
      clipped[j] = Math.max(-8.0, Math.min(8.0, unclipped[j]));
    }
    return clipped;
  }

  public double[] transformModelFeatures(double[] raw) {
    return projectIndices(transform(raw),
        modelFeatureIndices != null ? modelFeatureIndices : DEFAULT_MODEL_INDICES);
  }

  public double[] transformClusterFeatures(double[] raw) {
    return projectIndices(transform(raw),
        clusterFeatureIndices != null ? clusterFeatureIndices : DEFAULT_CLUSTER_INDICES);
  }

  public List<String> resolvedModelFeatureNames() {
    List<Integer> idxList = modelFeatureIndices != null ? modelFeatureIndices : DEFAULT_MODEL_INDICES;
    return namesForIndices(idxList);
  }

  public List<String> resolvedClusterFeatureNames() {
    List<Integer> idxList = clusterFeatureIndices != null ? clusterFeatureIndices : DEFAULT_CLUSTER_INDICES;
    return namesForIndices(idxList);
  }

  public double maxAbsUnclippedModelZScore(double[] raw) {
    double[] unclipped = transformUnclipped(raw);
    List<Integer> idxList = modelFeatureIndices != null ? modelFeatureIndices : DEFAULT_MODEL_INDICES;
    double maxAbs = 0.0;
    for (int idx : idxList) {
      maxAbs = Math.max(maxAbs, Math.abs(unclipped[idx]));
    }
    return maxAbs;
  }

  public Map<String, Double> topZScoreDrivers(double[] raw, int limit) {
    double[] unclipped = transformUnclipped(raw);
    List<Integer> idxList = modelFeatureIndices != null ? modelFeatureIndices : DEFAULT_MODEL_INDICES;
    List<Map.Entry<String, Double>> entries = new ArrayList<>(idxList.size());
    for (int idx : idxList) {
      if (idx < featureNames.size()) {
        entries.add(Map.entry(featureNames.get(idx), Math.round(unclipped[idx] * 100.0) / 100.0));
      }
    }
    entries.sort((a, b) -> Double.compare(Math.abs(b.getValue()), Math.abs(a.getValue())));
    Map<String, Double> result = new LinkedHashMap<>();
    for (int i = 0; i < Math.min(limit, entries.size()); i++) {
      result.put(entries.get(i).getKey(), entries.get(i).getValue());
    }
    return result;
  }

  private double[] projectIndices(double[] full, List<Integer> idxList) {
    double[] vec = new double[idxList.size()];
    for (int k = 0; k < idxList.size(); k++) {
      vec[k] = full[idxList.get(k)];
    }
    return vec;
  }

  private List<String> namesForIndices(List<Integer> idxList) {
    List<String> names = new ArrayList<>(idxList.size());
    for (int idx : idxList) {
      names.add(featureNames.get(idx));
    }
    return names;
  }

  private static double[] applyMonotonicTransform(double[] raw, Set<Integer> logIndices, double[] fallbackMeans) {
    int dim = raw.length;
    double[] out = new double[dim];
    for (int j = 0; j < dim; j++) {
      double val = raw[j];
      if (!Double.isFinite(val)) {
        out[j] = fallbackMeans != null && j < fallbackMeans.length ? fallbackMeans[j] : 0.0;
      } else if (logIndices.contains(j)) {
        out[j] = Math.log1p(Math.max(0.0, val));
      } else {
        out[j] = val;
      }
    }
    return out;
  }
}
