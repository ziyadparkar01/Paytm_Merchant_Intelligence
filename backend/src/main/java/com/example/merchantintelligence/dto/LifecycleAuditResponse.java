package com.example.merchantintelligence.dto;

import java.time.LocalDateTime;

/**
 * A single recorded lifecycle status transition for a Copilot recommendation.
 */
public record LifecycleAuditResponse(
    Long id,
    Long recommendationId,
    String ownerSub,
    String fromStatus,
    String toStatus,
    LocalDateTime occurredAt,
    String actor,
    String note,
    String modelVersion
) {
}
