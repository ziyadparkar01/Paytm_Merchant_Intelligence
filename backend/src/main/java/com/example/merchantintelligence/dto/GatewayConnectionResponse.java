package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.model.GatewayConnection;
import com.example.merchantintelligence.service.GatewayService;
import java.time.LocalDateTime;

/**
 * Sanitized gateway connection summary returned to the frontend (never includes secrets).
 */
public record GatewayConnectionResponse(
    Long id,
    String provider,
    String merchantId,
    String displayName,
    String maskedKeyHint,
    String status,
    LocalDateTime lastSyncedAt,
    long transactionCount,
    boolean active
) {
  public static GatewayConnectionResponse from(
      GatewayConnection conn,
      long txCount,
      String activeMerchantId) {
    return new GatewayConnectionResponse(
        conn.getId(),
        conn.getProvider(),
        conn.getMerchantId(),
        GatewayService.sanitizeDisplayName(conn.getDisplayName()),
        conn.getMaskedKeyHint(),
        conn.getStatus(),
        conn.getLastSyncedAt(),
        txCount,
        conn.getMerchantId().equalsIgnoreCase(activeMerchantId)
    );
  }
}
