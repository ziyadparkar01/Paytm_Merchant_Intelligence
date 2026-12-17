package com.example.merchantintelligence.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Summary returned after syncing a payment gateway or importing CSV/PDF records.
 */
public record SyncResultResponse(
    String merchantId,
    String provider,
    int fetchedCount,
    int insertedCount,
    int skippedDuplicates,
    LocalDateTime syncedAt,
    String message,
    int rejectedCount,
    List<String> rowErrors,
    String normalizedSource
) {

  public SyncResultResponse(
      String merchantId,
      String provider,
      int fetchedCount,
      int insertedCount,
      int skippedDuplicates,
      LocalDateTime syncedAt,
      String message) {
    this(merchantId, provider, fetchedCount, insertedCount, skippedDuplicates,
        syncedAt, message, 0, List.of(), provider);
  }
}
