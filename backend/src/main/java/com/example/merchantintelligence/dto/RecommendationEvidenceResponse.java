package com.example.merchantintelligence.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Immutable evidence snapshot captured for a Copilot recommendation at decision time.
 */
public record RecommendationEvidenceResponse(
    Long recommendationId,
    String merchantId,
    String ownerSub,
    String recommendationCategory,
    String modelVersion,
    String reliabilityStatus,
    String dataQualityStatus,
    List<EvidenceItem> evidenceItems,
    String immutableSnapshotJson,
    LocalDateTime capturedAt
) {
}
