package com.example.merchantintelligence.ml;

import java.util.Optional;

/**
 * Registry contract for loaded serialized Java ML models.
 */
public interface MlModelRegistry {

  enum RegistryStatus {
    READY,
    MISSING,
    CORRUPT
  }

  boolean isReady();

  RegistryStatus getStatus();

  String getModelPath();

  Optional<ModelManifest> getManifest();

  String getLastError();

  MlPrediction predict(MerchantFeatures features);

  void reload();
}
