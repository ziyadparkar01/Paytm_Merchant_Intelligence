package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;

/**
 * Readiness status of DPDP consent, uploaded merchant data, data quality assessment,
 * self-historical baseline, and mandatory Java ML model artifacts.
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
    String modelError,
    DataQualityReport dataQuality,
    HistoricalSelfComparison historicalComparison
) {

  public CopilotStatusResponse(
      boolean consentGranted,
      boolean aiCoreConfigured,
      String aiModel,
      long uploadedTransactionCount,
      long merchantCollectionCount,
      String modelStatus,
      String modelVersion,
      String datasetOrigin,
      String modelError) {
    this(consentGranted, aiCoreConfigured, aiModel, uploadedTransactionCount,
        merchantCollectionCount, modelStatus, modelVersion, datasetOrigin, modelError,
        null, null);
  }

  public CopilotStatusResponse(
      boolean consentGranted,
      boolean aiCoreConfigured,
      String aiModel,
      long uploadedTransactionCount,
      long merchantCollectionCount) {
    this(consentGranted, aiCoreConfigured, aiModel, uploadedTransactionCount,
        merchantCollectionCount, aiCoreConfigured ? "READY" : "MISSING",
        aiCoreConfigured ? "2.1.0" : "NONE", "SYNTHETIC_CHRONO_LEDGER_V2", "",
        null, null);
  }
}
