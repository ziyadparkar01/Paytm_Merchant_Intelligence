package com.example.merchantintelligence.dto;

/**
 * Explicit consent selections submitted by a merchant under DPDP notice.
 */
public record ConsentRequest(
    boolean transactionAnalysisAllowed,
    boolean anonymizedAiProcessingAllowed,
    boolean actionRecommendationsAllowed
) {
}
