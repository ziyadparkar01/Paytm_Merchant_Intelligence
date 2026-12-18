package com.example.merchantintelligence.model;

/**
 * Provenance of a transaction's {@link PaymentProvider} classification so analytics can
 * distinguish verified source fields from manually supplied or unclassified records.
 */
public enum ProviderSource {
  EXPLICIT_SOURCE,
  MANUAL_DECLARED,
  UNCLASSIFIED;

  public static ProviderSource parseOrDefault(String raw, PaymentProvider resolvedProvider) {
    if (resolvedProvider == null || resolvedProvider == PaymentProvider.UNKNOWN) {
      return UNCLASSIFIED;
    }
    if (raw == null || raw.isBlank()) {
      return EXPLICIT_SOURCE;
    }
    String norm = raw.trim().toUpperCase().replace('-', '_').replace(' ', '_');
    return switch (norm) {
      case "MANUAL_DECLARED", "MANUAL", "SELF_REPORTED" -> MANUAL_DECLARED;
      case "UNCLASSIFIED", "UNKNOWN" -> UNCLASSIFIED;
      default -> EXPLICIT_SOURCE;
    };
  }
}
