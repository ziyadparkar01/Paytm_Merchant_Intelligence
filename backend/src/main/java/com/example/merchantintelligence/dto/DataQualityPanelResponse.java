package com.example.merchantintelligence.dto;

import com.example.merchantintelligence.dto.MerchantIntelligencePayload.DataQualityReport;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.HistoricalSelfComparison;
import java.util.List;
import java.util.Map;

/**
 * Data-quality and self-historical comparison panel shown alongside a recommendation.
 */
public record DataQualityPanelResponse(
    DataQualityReport dataQuality,
    HistoricalSelfComparison historicalComparison,
    List<String> limitationsAndUncertainty,
    boolean analysisAllowed,
    Map<String, Object> thresholds
) {
}
