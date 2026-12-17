package com.example.merchantintelligence.ml;

import java.util.ArrayList;
import java.util.List;
import org.tribuo.Example;
import org.tribuo.Feature;
import org.tribuo.MutableDataset;
import org.tribuo.Output;
import org.tribuo.OutputFactory;
import org.tribuo.impl.ArrayExample;
import org.tribuo.provenance.SimpleDataSourceProvenance;

/**
 * Shared Tribuo dataset and example construction helpers plus real Euclidean clustering metrics.
 */
public final class TribuoDatasetHelper {

  private TribuoDatasetHelper() {
  }

  public static <T extends Output<T>> Example<T> toExample(
      T output,
      double[] scaledVector,
      List<String> featureNames) {
    List<Feature> feats = new ArrayList<>(scaledVector.length);
    for (int i = 0; i < scaledVector.length; i++) {
      feats.add(new Feature(featureNames.get(i), scaledVector[i]));
    }
    return new ArrayExample<>(output, feats);
  }

  public static <T extends Output<T>> MutableDataset<T> buildDataset(
      String name,
      OutputFactory<T> factory,
      List<Example<T>> examples) {
    SimpleDataSourceProvenance prov = new SimpleDataSourceProvenance(name, factory);
    return new MutableDataset<>(examples, prov, factory);
  }

  public static double euclideanDistance(double[] a, double[] b) {
    double sum = 0.0;
    for (int i = 0; i < a.length && i < b.length; i++) {
      double d = a[i] - b[i];
      sum += d * d;
    }
    return Math.sqrt(sum);
  }

  /**
   * Computes mean Silhouette coefficient on held-out scaled vectors and their predicted cluster IDs.
   */
  public static double computeSilhouetteScore(List<double[]> vectors, List<Integer> labels) {
    int n = vectors.size();
    if (n < 3) {
      return 0.0;
    }
    double sum = 0.0;
    int valid = 0;
    for (int i = 0; i < n; i++) {
      int ci = labels.get(i);
      double aSum = 0.0;
      int aCount = 0;
      java.util.Map<Integer, double[]> otherSums = new java.util.HashMap<>();
      for (int j = 0; j < n; j++) {
        if (i == j) {
          continue;
        }
        double dist = euclideanDistance(vectors.get(i), vectors.get(j));
        int cj = labels.get(j);
        if (cj == ci) {
          aSum += dist;
          aCount++;
        } else {
          double[] acc = otherSums.computeIfAbsent(cj, k -> new double[2]);
          acc[0] += dist;
          acc[1] += 1.0;
        }
      }
      if (aCount == 0 || otherSums.isEmpty()) {
        continue;
      }
      double a = aSum / aCount;
      double b = Double.POSITIVE_INFINITY;
      for (double[] acc : otherSums.values()) {
        b = Math.min(b, acc[0] / acc[1]);
      }
      double denom = Math.max(a, b);
      if (denom > 0.0) {
        sum += (b - a) / denom;
        valid++;
      }
    }
    return valid == 0 ? 0.0 : sum / valid;
  }
}
