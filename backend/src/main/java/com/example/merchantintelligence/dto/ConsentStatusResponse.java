package com.example.merchantintelligence.dto;

import java.time.LocalDateTime;

/**
 * Current DPDP consent state and data privacy notice metadata for the signed-in merchant.
 */
public record ConsentStatusResponse(
    boolean active,
    String consentVersion,
    boolean transactionAnalysisAllowed,
    boolean anonymizedAiProcessingAllowed,
    boolean actionRecommendationsAllowed,
    LocalDateTime grantedAt,
    LocalDateTime revokedAt,
    String dataPrivacyNotice
) {
}
