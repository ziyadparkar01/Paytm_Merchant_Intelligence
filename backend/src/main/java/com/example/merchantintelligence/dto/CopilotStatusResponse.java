package com.example.merchantintelligence.dto;

/**
 * Readiness status of the DPDP consent, uploaded merchant data, and required AI core.
 */
public record CopilotStatusResponse(
    boolean consentGranted,
    boolean aiCoreConfigured,
    String aiModel,
    long uploadedTransactionCount,
    long merchantCollectionCount
) {
}
