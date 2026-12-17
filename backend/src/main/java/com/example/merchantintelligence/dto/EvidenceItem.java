package com.example.merchantintelligence.dto;

import java.util.List;

/**
 * One immutable, source-traceable piece of evidence backing a recommendation decision.
 */
public record EvidenceItem(
    String metricKey,
    String metricValue,
    String observedFact,
    List<String> sourceColumns,
    String derivationNote,
    String limitation
) {
}
