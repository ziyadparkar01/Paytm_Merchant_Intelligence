package com.example.merchantintelligence.dto;

/**
 * Readiness status of DPDP consent, uploaded merchant data, and mandatory Java ML model artifacts.
 */
public record CopilotStatusResponse(
    boolean consentGranted,
    boolean aiCoreConfigured,
    String aiModel,
    long uploadedTransactionCount,
    long merchantCollectionCount,
    String modelStatus,
    String modelVersion,
    String datasetOrigin,
    String modelError
) {

  public CopilotStatusResponse(
      boolean consentGranted,
      boolean aiCoreConfigured,
      String aiModel,
      long uploadedTransactionCount,
      long merchantCollectionCount) {
    this(consentGranted, aiCoreConfigured, aiModel, uploadedTransactionCount,
        merchantCollectionCount, aiCoreConfigured ? "READY" : "MISSING",
        aiCoreConfigured ? "1.0.0" : "NONE", "SYNTHETIC_GENERATOR_V1", "");
  }
}
