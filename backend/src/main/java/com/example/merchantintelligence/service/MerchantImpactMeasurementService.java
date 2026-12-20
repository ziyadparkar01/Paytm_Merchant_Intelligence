package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.ImpactMeasurementPayload.BaselineSnapshotResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ComparabilityReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ForecastVsActualReport;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactInterpretation;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.PostInterventionBatch;
import com.example.merchantintelligence.model.RecommendationBaselineSnapshot;
import com.example.merchantintelligence.model.RecommendationIntervention;
import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Pure, deterministic Phase 3 calculation, comparability, forecast-vs-actual,
 * and non-causal impact interpretation engine. Never invents missing metrics,
 * never divides by zero, and never claims causation from simple before/after deltas.
 */
@Service
public class MerchantImpactMeasurementService {

  public static final String CALCULATION_VERSION = "5.0.0";
  public static final String COMP_VALID = "VALID";
  public static final String COMP_LIMITED = "LIMITED_COMPARABILITY";
  public static final String COMP_INSUFFICIENT = "INSUFFICIENT_DATA";
  public static final String COMP_INVALID = "INVALID_COMPARISON";

  private static final BigDecimal HIGH_TICKET_INR = new BigDecimal("2000.00");
  private static final int MIN_VALID_TXNS = DecisionThresholds.MIN_TXNS_FOR_INFERENCE;
  private static final long MIN_OBSERVED_DAYS = DecisionThresholds.MIN_DAYS_FOR_INFERENCE;
  private static final int FORECAST_DAYS = 30;
  private static final String SYNTHETIC_DISCLOSURE = "Synthetic simulation only. Generated follow-up data.";

  public record PeriodMetrics(
      int txCount,
      LocalDateTime start,
      LocalDateTime end,
      long durationDays,
      BigDecimal totalVolumeInr,
      BigDecimal successfulVolumeInr,
      BigDecimal failedVolumeInr,
      Double successRatePct,
      Double failureRatePct,
      Double upiSharePct,
      Double cardOtherSharePct,
      BigDecimal avgTicketInr,
      long highTicketCount,
      Double highTicketFailureRatePct,
      BigDecimal pendingSettlementInr,
      Double avgSettlementDelayHours,
      boolean settlementMetricsAvailable
  ) {
  }

  public RecommendationBaselineSnapshot buildBaselineSnapshot(
      CopilotRecommendation rec,
      List<Transaction> collections,
      String sourceBatchId,
      LocalDateTime now) {

    PeriodMetrics m = computePeriodMetrics(collections);
    if (m.txCount() < MIN_VALID_TXNS || m.durationDays() < MIN_OBSERVED_DAYS
        || m.totalVolumeInr() == null || m.totalVolumeInr().compareTo(BigDecimal.ZERO) <= 0) {
      String reason = m.txCount() < MIN_VALID_TXNS
          ? "Only " + m.txCount() + " valid transaction(s) at approval; minimum " + MIN_VALID_TXNS + " required for a baseline."
          : (m.durationDays() < MIN_OBSERVED_DAYS
              ? "Baseline window spans " + m.durationDays() + " day(s); minimum " + MIN_OBSERVED_DAYS + " days required."
              : "Total transaction volume is ₹0; cannot establish a baseline.");
      return new RecommendationBaselineSnapshot(
          rec.getId(),
          rec.getMerchantId(),
          rec.getOwnerSub(),
          sourceBatchId,
          now,
          m.start(),
          m.end(),
          false,
          reason,
          m.txCount(),
          m.totalVolumeInr(),
          m.successfulVolumeInr(),
          m.failedVolumeInr(),
          m.successRatePct(),
          m.failureRatePct(),
          m.upiSharePct(),
          m.cardOtherSharePct(),
          m.avgTicketInr(),
          m.highTicketCount(),
          m.highTicketFailureRatePct(),
          null,
          null,
          false,
          rec.getModelVersion(),
          rec.getRecommendationCategory(),
          rec.getReliabilityStatus(),
          rec.getDataQualityStatus()
      );
    }

    RecommendationBaselineSnapshot snap = new RecommendationBaselineSnapshot(
        rec.getId(),
        rec.getMerchantId(),
        rec.getOwnerSub(),
        sourceBatchId,
        now,
        m.start(),
        m.end(),
        true,
        null,
        m.txCount(),
        m.totalVolumeInr(),
        m.successfulVolumeInr(),
        m.failedVolumeInr(),
        m.successRatePct(),
        m.failureRatePct(),
        m.upiSharePct(),
        m.cardOtherSharePct(),
        m.avgTicketInr(),
        m.highTicketCount(),
        m.highTicketFailureRatePct(),
        m.pendingSettlementInr(),
        m.avgSettlementDelayHours(),
        m.settlementMetricsAvailable(),
        rec.getModelVersion(),
        rec.getRecommendationCategory(),
        rec.getReliabilityStatus(),
        rec.getDataQualityStatus()
    );
    ProviderMixSummary pm = computeProviderMix(collections, m.successfulVolumeInr());
    snap.applyProviderMix(
        pm.paytmSharePct(),
        pm.otherProviderSharePct(),
        pm.unknownProviderSharePct(),
        pm.providerAttributionCoveragePct(),
        pm.paytmAttributedCount(),
        pm.paytmAttributedValueInr());
    return snap;
  }

  public PeriodMetrics computePeriodMetrics(List<Transaction> raw) {
    if (raw == null || raw.isEmpty()) {
      return new PeriodMetrics(
          0, null, null, 0L, null, null, null,
          null, null, null, null, null, 0L, null, null, null, false);
    }

    List<Transaction> valid = new ArrayList<>();
    LocalDateTime minTime = null;
    LocalDateTime maxTime = null;
    for (Transaction tx : raw) {
      if (tx == null || tx.getAmount() == null || tx.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
        continue;
      }
      valid.add(tx);
      if (tx.getTransactionTime() != null) {
        if (minTime == null || tx.getTransactionTime().isBefore(minTime)) {
          minTime = tx.getTransactionTime();
        }
        if (maxTime == null || tx.getTransactionTime().isAfter(maxTime)) {
          maxTime = tx.getTransactionTime();
        }
      }
    }
    if (valid.isEmpty()) {
      return new PeriodMetrics(
          0, null, null, 0L, null, null, null,
          null, null, null, null, null, 0L, null, null, null, false);
    }

    long durationDays = periodDays(minTime, maxTime);

    BigDecimal totalVol = BigDecimal.ZERO;
    BigDecimal successVol = BigDecimal.ZERO;
    BigDecimal failedVol = BigDecimal.ZERO;
    BigDecimal pendingSettlement = BigDecimal.ZERO;
    long successCount = 0;
    long failedCount = 0;
    long upiCount = 0;
    long highTicketCount = 0;
    long highTicketFailed = 0;
    double delaySum = 0.0;
    int delaySamples = 0;
    boolean settlementObserved = false;

    for (Transaction tx : valid) {
      BigDecimal amt = tx.getAmount().setScale(2, RoundingMode.HALF_UP);
      totalVol = totalVol.add(amt);

      String status = tx.getStatus() == null ? "" : tx.getStatus().trim().toUpperCase(Locale.ROOT);
      boolean isSuccess = "SUCCESS".equals(status);
      boolean isFailed = "FAILED".equals(status);
      if (isSuccess) {
        successCount++;
        successVol = successVol.add(amt);
      } else if (isFailed) {
        failedCount++;
        failedVol = failedVol.add(amt);
      }

      boolean isUpi = isUpi(tx);
      if (isUpi) {
        upiCount++;
      }

      if (amt.compareTo(HIGH_TICKET_INR) > 0) {
        highTicketCount++;
        if (isFailed) {
          highTicketFailed++;
        }
      }

      String sStatus = tx.getSettlementStatus() == null
          ? "" : tx.getSettlementStatus().trim().toUpperCase(Locale.ROOT);
      if (tx.awaitingSettlement()) {
        pendingSettlement = pendingSettlement.add(tx.pendingNetAmount());
        settlementObserved = true;
      } else if (isSuccess && ("SETTLED".equals(sStatus) || "DISCREPANCY".equals(sStatus))) {
        settlementObserved = true;
      }
      if (isSuccess && tx.getSettledAt() != null && tx.getTransactionTime() != null
          && !tx.getSettledAt().isBefore(tx.getTransactionTime())) {
        long hours = Math.max(1L, Duration.between(tx.getTransactionTime(), tx.getSettledAt()).toHours());
        delaySum += Math.min(240.0, hours);
        delaySamples++;
        settlementObserved = true;
      }
    }

    int n = valid.size();
    Double successRatePct = round2Pct(successCount * 100.0 / n);
    Double failureRatePct = round2Pct(failedCount * 100.0 / n);
    Double upiSharePct = round2Pct(upiCount * 100.0 / n);
    Double cardOtherSharePct = round2Pct((n - upiCount) * 100.0 / n);
    BigDecimal avgTicket = totalVol.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP);
    Double htFailRatePct = highTicketCount > 0 ? round2Pct(highTicketFailed * 100.0 / highTicketCount) : null;
    BigDecimal pendingOut = settlementObserved ? pendingSettlement.setScale(2, RoundingMode.HALF_UP) : null;
    Double avgDelayOut = delaySamples > 0 ? round2Pct(delaySum / delaySamples) : null;

    return new PeriodMetrics(
        n,
        minTime,
        maxTime,
        durationDays,
        totalVol.setScale(2, RoundingMode.HALF_UP),
        successVol.setScale(2, RoundingMode.HALF_UP),
        failedVol.setScale(2, RoundingMode.HALF_UP),
        successRatePct,
        failureRatePct,
        upiSharePct,
        cardOtherSharePct,
        avgTicket,
        highTicketCount,
        htFailRatePct,
        pendingOut,
        avgDelayOut,
        settlementObserved
    );
  }

  public ComparabilityReport validateComparability(
      RecommendationBaselineSnapshot baseline,
      RecommendationIntervention intervention,
      PostInterventionBatch postBatch,
      List<Transaction> postCollections,
      String expectedCurrency) {

    List<String> passed = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    List<String> blocking = new ArrayList<>();

    if (isSimulation(baseline, postCollections)) {
      passed.add(SYNTHETIC_DISCLOSURE);
    }

    if (baseline == null) {
      blocking.add("Baseline snapshot is missing; recommendation must be approved with valid history first.");
      return new ComparabilityReport(COMP_INVALID, 0L, 0L, false, passed, warnings, blocking);
    }
    if (!baseline.isAvailable()) {
      blocking.add(baseline.getUnavailableReason() != null
          ? baseline.getUnavailableReason()
          : "Baseline snapshot was marked unavailable.");
      return new ComparabilityReport(COMP_INSUFFICIENT, 0L, 0L, false, passed, warnings, blocking);
    }
    if (postBatch == null) {
      blocking.add("No post-intervention CSV batch has been uploaded yet.");
      return new ComparabilityReport(COMP_INSUFFICIENT, baselineDays(baseline), 0L, false, passed, warnings, blocking);
    }
    if (!Objects.equals(baseline.getMerchantId(), postBatch.getMerchantId())
        || !Objects.equals(baseline.getOwnerSub(), postBatch.getOwnerSub())) {
      blocking.add("Workspace or merchant ownership mismatch between baseline and post-intervention batch.");
    } else {
      passed.add("Merchant and workspace ownership verified.");
    }

    String postCurr = postBatch.getCurrency() == null ? "INR" : postBatch.getCurrency().trim().toUpperCase(Locale.ROOT);
    String expCurr = expectedCurrency == null ? "INR" : expectedCurrency.trim().toUpperCase(Locale.ROOT);
    if (!expCurr.equals(postCurr)) {
      blocking.add("Currency mismatch: baseline uses " + expCurr + " while post batch uses " + postCurr + ".");
    } else {
      passed.add("Currency (" + expCurr + ") matches baseline.");
    }

    if (baseline.getSourceBatchId() != null && baseline.getSourceBatchId().equals(postBatch.getBatchId())) {
      blocking.add("Post-intervention batch reuses the same batch ID as the baseline.");
    }

    PeriodMetrics post = computePeriodMetrics(postCollections);
    long baseDays = baselineDays(baseline);
    long postDays = post.durationDays();

    if (baseline.getMeasurementStart() == null || baseline.getMeasurementEnd() == null
        || baseline.getMeasurementEnd().isBefore(baseline.getMeasurementStart())) {
      blocking.add("Baseline measurement start/end dates are missing or invalid.");
    }
    if (post.start() == null || post.end() == null || post.end().isBefore(post.start())) {
      blocking.add("Post-intervention measurement start/end dates are missing or invalid.");
    }

    if (baseline.getMeasurementEnd() != null && post.start() != null
        && !post.start().isAfter(baseline.getMeasurementEnd())) {
      blocking.add("The follow-up overlaps the baseline or precedes it.");
    }
    if (intervention == null || intervention.getActivatedAt() == null) {
      blocking.add("Intervention activation timestamp is missing; activate the recommendation before measuring post-intervention impact.");
    } else if (post.end() != null && !post.end().isAfter(intervention.getActivatedAt())) {
      blocking.add("Post-intervention ledger ends on or before the intervention activation timestamp ("
          + intervention.getActivatedAt() + ").");
    } else if (post.start() != null && post.start().isBefore(intervention.getActivatedAt())) {
      blocking.add("Post-intervention ledger includes transactions before activation.");
    } else if (baseline.getMeasurementEnd() != null
        && !baseline.getMeasurementEnd().isBefore(intervention.getActivatedAt())) {
      blocking.add("The baseline includes transactions at or after activation.");
    } else if (post.start() != null) {
      passed.add("Post-intervention dates follow activation timestamp.");
    }

    if (!blocking.isEmpty()) {
      return new ComparabilityReport(COMP_INVALID, baseDays, postDays, false, passed, warnings, blocking);
    }

    if (post.txCount() < MIN_VALID_TXNS || postDays < MIN_OBSERVED_DAYS) {
      blocking.add("Post-intervention dataset has insufficient history (" + post.txCount()
          + " valid txns over " + postDays + " days; need >=" + MIN_VALID_TXNS + " txns over >=" + MIN_OBSERVED_DAYS + " days).");
      return new ComparabilityReport(COMP_INSUFFICIENT, baseDays, postDays, false, passed, warnings, blocking);
    }
    passed.add("Sufficient transaction counts in baseline (" + baseline.getTransactionCount()
        + ") and post-intervention (" + post.txCount() + ").");

    boolean normalizeToDaily = baseDays != postDays;
    if (normalizeToDaily) {
      warnings.add("Unequal measurement durations (" + baseDays + "d baseline vs " + postDays
          + "d post). Volume and transaction counts are normalized to daily rates.");
    } else {
      passed.add("Equal measurement durations (" + baseDays + " days each).");
    }

    if (baseline.isSettlementMetricsAvailable() != post.settlementMetricsAvailable()) {
      warnings.add("Settlement data was available in only one period. Settlement deltas are omitted.");
    }

    String status = warnings.isEmpty() ? COMP_VALID : COMP_LIMITED;
    return new ComparabilityReport(status, baseDays, postDays, normalizeToDaily, passed, warnings, blocking);
  }

  public List<ImpactMetricDelta> calculateMetrics(
      RecommendationBaselineSnapshot baseline,
      List<Transaction> postCollections,
      ComparabilityReport comparability) {

    if (baseline == null || !baseline.isAvailable()
        || COMP_INVALID.equals(comparability.status())
        || COMP_INSUFFICIENT.equals(comparability.status())) {
      return List.of();
    }

    PeriodMetrics post = computePeriodMetrics(postCollections);
    boolean norm = comparability.normalizedToDaily();
    long bDays = Math.max(1L, comparability.baselineDurationDays());
    long pDays = Math.max(1L, comparability.postDurationDays());

    List<ImpactMetricDelta> deltas = new ArrayList<>();
    deltas.add(volumeDelta("total_volume_inr", norm ? "Daily Total Volume" : "Total Transaction Volume",
        norm ? "INR/day" : "INR",
        scaleDaily(baseline.getTotalVolumeInr(), bDays, norm),
        scaleDaily(post.totalVolumeInr(), pDays, norm), true, norm));
    deltas.add(volumeDelta("successful_volume_inr", norm ? "Daily Successful Volume" : "Successful Volume",
        norm ? "INR/day" : "INR",
        scaleDaily(baseline.getSuccessfulVolumeInr(), bDays, norm),
        scaleDaily(post.successfulVolumeInr(), pDays, norm), true, norm));
    deltas.add(volumeDelta("failed_volume_inr", norm ? "Daily Failed Volume" : "Failed Volume",
        norm ? "INR/day" : "INR",
        scaleDaily(baseline.getFailedVolumeInr(), bDays, norm),
        scaleDaily(post.failedVolumeInr(), pDays, norm), false, norm));

    BigDecimal bTx = norm
        ? BigDecimal.valueOf(baseline.getTransactionCount()).divide(BigDecimal.valueOf(bDays), 2, RoundingMode.HALF_UP)
        : BigDecimal.valueOf(baseline.getTransactionCount()).setScale(2, RoundingMode.HALF_UP);
    BigDecimal pTx = norm
        ? BigDecimal.valueOf(post.txCount()).divide(BigDecimal.valueOf(pDays), 2, RoundingMode.HALF_UP)
        : BigDecimal.valueOf(post.txCount()).setScale(2, RoundingMode.HALF_UP);
    deltas.add(volumeDelta("transaction_count", norm ? "Daily Transaction Count" : "Transaction Count",
        norm ? "txns/day" : "txns", bTx, pTx, true, norm));

    deltas.add(rateDelta("success_rate_pct", "Success Rate",
        baseline.getSuccessRatePct(), post.successRatePct(), true));
    deltas.add(rateDelta("failure_rate_pct", "Failure Rate",
        baseline.getFailureRatePct(), post.failureRatePct(), false));

    deltas.add(volumeDelta("avg_ticket_inr", "Average Ticket Size", "INR",
        baseline.getAvgTicketInr(), post.avgTicketInr(), true, false));
    deltas.add(rateDelta("upi_share_pct", "UPI Transaction Share",
        baseline.getUpiSharePct(), post.upiSharePct(), true));
    deltas.add(rateDelta("high_ticket_failure_rate_pct", "High-Ticket (>₹2,000) Failure Rate",
        baseline.getHighTicketFailureRatePct(), post.highTicketFailureRatePct(), false));

    deltas.add(volumeDelta("pending_settlement_inr", "Pending Settlement", "INR",
        baseline.isSettlementMetricsAvailable() ? baseline.getPendingSettlementInr() : null,
        post.settlementMetricsAvailable() ? post.pendingSettlementInr() : null, false, false));
    deltas.add(scalarDelta("avg_settlement_delay_hours", "Average Settlement Delay", "hours",
        baseline.getAvgSettlementDelayHours(), post.avgSettlementDelayHours(), false));

    ProviderMixSummary postMix = computeProviderMix(postCollections, post.successfulVolumeInr());
    if (baseline.getPaytmSharePct() != null || postMix.paytmSharePct() != null) {
      deltas.add(rateDelta("paytm_share_pct", "Paytm Payment Share (Classified)",
          baseline.getPaytmSharePct(), postMix.paytmSharePct(), true));
      deltas.add(rateDelta("other_provider_share_pct", "Other-Provider Share (Classified)",
          baseline.getOtherProviderSharePct(), postMix.otherProviderSharePct(), false));
      BigDecimal bPaytmVal = baseline.getPaytmAttributedValueInr();
      BigDecimal pPaytmVal = postMix.paytmAttributedValueInr();
      if (norm && bPaytmVal != null) {
        bPaytmVal = bPaytmVal.divide(BigDecimal.valueOf(bDays), 2, RoundingMode.HALF_UP);
      }
      if (norm && pPaytmVal != null) {
        pPaytmVal = pPaytmVal.divide(BigDecimal.valueOf(pDays), 2, RoundingMode.HALF_UP);
      }
      deltas.add(volumeDelta("paytm_attributed_value_inr",
          norm ? "Daily Paytm-Attributed Value" : "Paytm-Attributed Value",
          norm ? "INR/day" : "INR", bPaytmVal, pPaytmVal, true, norm));

      BigDecimal bPaytmCnt = baseline.getPaytmAttributedCount() != null
          ? BigDecimal.valueOf(baseline.getPaytmAttributedCount()) : null;
      BigDecimal pPaytmCnt = BigDecimal.valueOf(postMix.paytmAttributedCount());
      if (norm && bPaytmCnt != null) {
        bPaytmCnt = bPaytmCnt.divide(BigDecimal.valueOf(bDays), 2, RoundingMode.HALF_UP);
      }
      if (norm) {
        pPaytmCnt = pPaytmCnt.divide(BigDecimal.valueOf(pDays), 2, RoundingMode.HALF_UP);
      }
      deltas.add(volumeDelta("paytm_attributed_count",
          norm ? "Daily Paytm-Attributed Txns" : "Paytm-Attributed Txns",
          norm ? "txns/day" : "txns", bPaytmCnt, pPaytmCnt, true, norm));
    }

    return deltas;
  }

  public ForecastVsActualReport evaluateForecastVsActual(
      CopilotRecommendation rec,
      RecommendationBaselineSnapshot baseline,
      List<Transaction> postCollections,
      ComparabilityReport comparability) {

    String disclosure = isSimulation(baseline, postCollections) ? "Synthetic simulation only. " : "";
    String uncertainty = "The ML model was trained on synthetic data. ";
    if (rec == null || rec.getProjected30dVolumeInr() == null || rec.getProjected30dVolumeInr().signum() <= 0) {
      return new ForecastVsActualReport(
          false, null, null, null, rec != null ? rec.getAnalyzedAt() : null,
          FORECAST_DAYS, rec != null ? rec.getModelVersion() : null, null, null, null, null,
          uncertainty + "Original forecast was unavailable or non-positive.",
          disclosure + "Forecast comparison skipped because no valid model forecast exists.");
    }

    PeriodMetrics post = computePeriodMetrics(postCollections);
    BigDecimal forecast = rec.getProjected30dVolumeInr();
    BigDecimal observed = post.successfulVolumeInr();
    long postDays = post.durationDays();
    long priorDays = baseline == null ? 0 : baselineDays(baseline);
    uncertainty += (rec.getForecastLowerInr() != null && rec.getForecastUpperInr() != null)
        ? String.format(Locale.ROOT, "Original conformal band ₹%.2f to ₹%.2f. Coverage is not guaranteed.",
            rec.getForecastLowerInr(), rec.getForecastUpperInr())
        : "Original forecast uncertainty band was not recorded.";

    String skip = null;
    if (comparability == null || !(COMP_VALID.equals(comparability.status()) || COMP_LIMITED.equals(comparability.status()))
        || baseline == null || !baseline.isAvailable() || baseline.getSuccessfulVolumeInr() == null
        || priorDays < MIN_OBSERVED_DAYS || observed == null || post.txCount() < MIN_VALID_TXNS
        || priorDays != comparability.baselineDurationDays() || postDays != comparability.postDurationDays()) {
      skip = "No comparable baseline and follow-up periods are available.";
    } else if (postDays < 7) {
      skip = "The follow-up window (" + postDays + " days) is shorter than 7 days.";
    } else if (rec.getAnalyzedAt() != null && baseline.getMeasurementEnd().isAfter(rec.getAnalyzedAt())) {
      skip = "The approval baseline contains transactions dated after the forecast.";
    }
    if (skip != null) {
      return new ForecastVsActualReport(false, forecast, rec.getForecastLowerInr(), rec.getForecastUpperInr(),
          rec.getAnalyzedAt(), FORECAST_DAYS, rec.getModelVersion(), observed, null, null, null,
          uncertainty, disclosure + "Forecast comparison skipped. " + skip);
    }

    // Both estimates face the same successful-volume target. Keep the raw upload and signed ML
    // error in their existing fields. A percentage relative to each forecast would bias the ranking.
    BigDecimal target = scaleTo30Days(observed, postDays);
    BigDecimal prior = scaleTo30Days(baseline.getSuccessfulVolumeInr(), priorDays);
    BigDecimal error = target.subtract(forecast).setScale(2, RoundingMode.HALF_UP);
    Double errorPct = round2Pct(error.doubleValue() * 100.0 / forecast.doubleValue());
    BigDecimal priorError = target.subtract(prior);
    int order = error.abs().compareTo(priorError.abs());
    String result = order == 0 ? "Absolute errors were equal."
        : order < 0 ? "ML was closer on this batch." : "The baseline was closer on this batch.";
    String explanation = disclosure + String.format(Locale.ROOT,
        "Observed successful volume ₹%.2f over %d days (30-day equivalent ₹%.2f). "
            + "ML forecast ₹%.2f, absolute error ₹%.2f. "
            + "Prior-volume baseline (%d days scaled to 30 days) ₹%.2f, absolute error ₹%.2f. "
            + "%s One observation cannot establish model superiority or intervention impact.",
        observed, postDays, target, forecast, error.abs(), priorDays, prior, priorError.abs(), result);

    if (postDays != FORECAST_DAYS || rec.getAnalyzedAt() == null
        || !post.start().toLocalDate().equals(rec.getAnalyzedAt().toLocalDate().plusDays(1))) {
      uncertainty += " This is a rate-based proxy. The batch does not establish the actual next 30 days.";
    }
    BigDecimal change = observed.subtract(baseline.getSuccessfulVolumeInr());
    if (priorDays != postDays) {
      change = priorError;
      uncertainty += " Baseline-to-post change uses 30-day equivalents for both periods.";
    }
    return new ForecastVsActualReport(true, forecast, rec.getForecastLowerInr(), rec.getForecastUpperInr(),
        rec.getAnalyzedAt(), FORECAST_DAYS, rec.getModelVersion(), observed, error, errorPct, change,
        uncertainty, explanation);
  }

  private static BigDecimal scaleTo30Days(BigDecimal amount, long days) {
    return amount.multiply(BigDecimal.valueOf(FORECAST_DAYS))
        .divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP);
  }

  public ImpactInterpretation interpret(
      ComparabilityReport comparability,
      List<ImpactMetricDelta> metrics) {
    return interpret(comparability, metrics, false);
  }

  ImpactInterpretation interpret(
      ComparabilityReport comparability, List<ImpactMetricDelta> metrics, boolean simulated) {
    List<String> improvements = new ArrayList<>();
    List<String> deteriorations = new ArrayList<>();
    List<String> unchanged = new ArrayList<>();
    List<String> missing = new ArrayList<>();

    for (ImpactMetricDelta d : metrics) {
      if (!d.available()) {
        missing.add(d.label() + ": " + d.explanation());
      } else if ("IMPROVED".equals(d.direction())) {
        improvements.add(d.label() + ": " + formatDeltaSummary(d));
      } else if ("DETERIORATED".equals(d.direction())) {
        deteriorations.add(d.label() + ": " + formatDeltaSummary(d));
      } else {
        unchanged.add(d.label() + ": no material observed change.");
      }
    }

    String headline;
    if (COMP_INVALID.equals(comparability.status()) || COMP_INSUFFICIENT.equals(comparability.status())) {
      headline = "Insufficient evidence or invalid comparison — cannot evaluate before/after change reliably.";
    } else if (!improvements.isEmpty() && deteriorations.isEmpty()) {
      headline = COMP_LIMITED.equals(comparability.status())
          ? "Observed improvement after intervention (with limited comparability)."
          : "Observed improvement after intervention.";
    } else if (improvements.isEmpty() && !deteriorations.isEmpty()) {
      headline = "Observed deterioration after intervention across tracked operational metrics.";
    } else if (!improvements.isEmpty() && !deteriorations.isEmpty()) {
      headline = "Mixed observed changes after intervention (both improvements and deteriorations present).";
    } else {
      headline = "No material observed change across comparable metrics.";
    }

    List<String> limitations = new ArrayList<>(comparability.warnings());
    if (simulated || comparability.checksPassed().contains(SYNTHETIC_DISCLOSURE)) {
      headline = "Synthetic simulation only. " + headline;
      limitations.add("The follow-up ledger contains generated transactions. These differences do not measure real merchant outcomes.");
    }
    limitations.add("Before/after comparison shows observed changes only; it cannot prove causation or isolate external factors (seasonality, pricing, buyer mix).");
    limitations.add("No guaranteed revenue recovery, cash migration, or customer retention is claimed without direct causal or POS evidence.");

    return new ImpactInterpretation(
        headline,
        improvements,
        deteriorations,
        unchanged,
        missing,
        comparability.status(),
        limitations
    );
  }

  private ImpactMetricDelta volumeDelta(
      String key, String label, String unit,
      BigDecimal base, BigDecimal post, boolean higherIsBetter, boolean normalized) {
    if (base == null || post == null) {
      return new ImpactMetricDelta(key, label, unit, base, post, null, null, null,
          "UNAVAILABLE", false, "Metric unavailable in baseline or post-intervention period.");
    }
    BigDecimal diff = post.subtract(base).setScale(2, RoundingMode.HALF_UP);
    Double pctDiff = base.compareTo(BigDecimal.ZERO) > 0
        ? round2Pct(diff.doubleValue() * 100.0 / base.doubleValue())
        : null;
    String dir = classifyDirection(diff.doubleValue(), base.doubleValue() == 0.0 ? 0.01 : Math.abs(base.doubleValue()) * 0.01, higherIsBetter);
    String note = (pctDiff == null && base.compareTo(BigDecimal.ZERO) == 0)
        ? "Baseline is 0; percentage change is undefined."
        : (normalized ? "Normalized to daily rate for unequal durations." : "Measured directly from uploaded ledger.");
    return new ImpactMetricDelta(key, label, unit, base, post, diff, pctDiff, null, dir, true, note);
  }

  private ImpactMetricDelta rateDelta(
      String key, String label, Double base, Double post, boolean higherIsBetter) {
    if (base == null || post == null) {
      return new ImpactMetricDelta(key, label, "%", null, null, null, null, null,
          "UNAVAILABLE", false, "Rate unavailable (zero denominator or missing data in one period).");
    }
    BigDecimal bDec = BigDecimal.valueOf(base).setScale(2, RoundingMode.HALF_UP);
    BigDecimal pDec = BigDecimal.valueOf(post).setScale(2, RoundingMode.HALF_UP);
    BigDecimal diff = pDec.subtract(bDec).setScale(2, RoundingMode.HALF_UP);
    Double pp = diff.doubleValue();
    Double pctDiff = Math.abs(base) > 1e-9 ? round2Pct((post - base) * 100.0 / base) : null;
    String dir = classifyDirection(pp, 0.5, higherIsBetter);
    String note = String.format(Locale.ROOT, "Rate change reported in percentage points (%+.2f pp).", pp);
    return new ImpactMetricDelta(key, label, "%", bDec, pDec, diff, pctDiff, pp, dir, true, note);
  }

  private ImpactMetricDelta scalarDelta(
      String key, String label, String unit, Double base, Double post, boolean higherIsBetter) {
    if (base == null || post == null) {
      return new ImpactMetricDelta(key, label, unit, null, null, null, null, null,
          "UNAVAILABLE", false, "Settlement timestamp data unavailable in one or both periods.");
    }
    BigDecimal bDec = BigDecimal.valueOf(base).setScale(2, RoundingMode.HALF_UP);
    BigDecimal pDec = BigDecimal.valueOf(post).setScale(2, RoundingMode.HALF_UP);
    BigDecimal diff = pDec.subtract(bDec).setScale(2, RoundingMode.HALF_UP);
    Double pctDiff = Math.abs(base) > 1e-9 ? round2Pct((post - base) * 100.0 / base) : null;
    String dir = classifyDirection(diff.doubleValue(), 0.5, higherIsBetter);
    return new ImpactMetricDelta(key, label, unit, bDec, pDec, diff, pctDiff, null, dir, true,
        "Computed from settledAt - transactionTime timestamps.");
  }

  private String classifyDirection(double diff, double neutralThreshold, boolean higherIsBetter) {
    if (Math.abs(diff) <= neutralThreshold) {
      return "UNCHANGED";
    }
    boolean up = diff > 0;
    return (up == higherIsBetter) ? "IMPROVED" : "DETERIORATED";
  }

  private BigDecimal scaleDaily(BigDecimal value, long days, boolean normalize) {
    if (value == null) return null;
    if (!normalize) return value.setScale(2, RoundingMode.HALF_UP);
    return value.divide(BigDecimal.valueOf(Math.max(1L, days)), 2, RoundingMode.HALF_UP);
  }

  private long baselineDays(RecommendationBaselineSnapshot baseline) {
    return periodDays(baseline.getMeasurementStart(), baseline.getMeasurementEnd());
  }

  private static long periodDays(LocalDateTime start, LocalDateTime end) {
    if (start == null || end == null || end.isBefore(start)) return 0L;
    return ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate()) + 1L;
  }

  private static boolean isSimulation(RecommendationBaselineSnapshot baseline, List<Transaction> post) {
    return (baseline != null && baseline.getMerchantId() != null && baseline.getMerchantId().startsWith("SYNTH_"))
        || (post != null && post.stream().filter(Objects::nonNull).anyMatch(Transaction::isPanelSample));
  }

  private boolean isUpi(Transaction t) {
    return "UPI".equalsIgnoreCase(t.getPaymentMethod())
        || (t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).contains("UPI"));
  }

  private Double round2Pct(double v) {
    if (!Double.isFinite(v)) return null;
    return Math.round(v * 100.0) / 100.0;
  }

  private String formatDeltaSummary(ImpactMetricDelta d) {
    if (d.percentagePointDiff() != null) {
      return String.format(Locale.ROOT, "%s -> %s (%+.2f pp)", d.baselineValue(), d.postValue(), d.percentagePointDiff());
    }
    if (d.pctDiff() != null) {
      return String.format(Locale.ROOT, "%s -> %s (%+.2f%%)", d.baselineValue(), d.postValue(), d.pctDiff());
    }
    return String.format(Locale.ROOT, "%s -> %s (%s %s)", d.baselineValue(), d.postValue(), d.absoluteDiff(), d.unit());
  }

  public BaselineSnapshotResponse toBaselineResponse(RecommendationBaselineSnapshot s) {
    return new BaselineSnapshotResponse(
        s.getId(), s.getRecommendationId(), s.getMerchantId(), s.getSourceBatchId(),
        s.getCapturedAt(), s.getMeasurementStart(), s.getMeasurementEnd(),
        s.isAvailable(), s.getUnavailableReason(), s.getTransactionCount(),
        s.getTotalVolumeInr(), s.getSuccessfulVolumeInr(), s.getFailedVolumeInr(),
        s.getSuccessRatePct(), s.getFailureRatePct(), s.getUpiSharePct(), s.getCardOtherSharePct(),
        s.getAvgTicketInr(), s.getHighTicketCount(), s.getHighTicketFailureRatePct(),
        s.getPendingSettlementInr(), s.getAvgSettlementDelayHours(), s.isSettlementMetricsAvailable(),
        s.getModelVersion(), s.getRecommendationCategory(), s.getReliabilityStatus(), s.getDataQualityStatus()
    );
  }

  private record ProviderMixSummary(
      Double paytmSharePct,
      Double otherProviderSharePct,
      Double unknownProviderSharePct,
      Double providerAttributionCoveragePct,
      long paytmAttributedCount,
      BigDecimal paytmAttributedValueInr
  ) {
  }

  private ProviderMixSummary computeProviderMix(List<Transaction> txs, BigDecimal eligibleSuccessVol) {
    if (txs == null || txs.isEmpty() || eligibleSuccessVol == null
        || eligibleSuccessVol.compareTo(BigDecimal.ZERO) <= 0) {
      return new ProviderMixSummary(null, null, null, null, 0L, BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
    }
    BigDecimal paytmVal = BigDecimal.ZERO;
    BigDecimal otherVal = BigDecimal.ZERO;
    long paytmCount = 0;
    for (Transaction t : txs) {
      if (t == null || t.getAmount() == null || t.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
        continue;
      }
      if (!"SUCCESS".equalsIgnoreCase(t.getStatus())) {
        continue;
      }
      PaymentProvider p = PaymentProvider.parseExplicit(t.getPaymentProvider());
      if (p == PaymentProvider.PAYTM) {
        paytmVal = paytmVal.add(t.getAmount());
        paytmCount++;
      } else if (p != PaymentProvider.UNKNOWN) {
        otherVal = otherVal.add(t.getAmount());
      }
    }
    BigDecimal classifiedVal = paytmVal.add(otherVal);
    double coveragePct = classifiedVal.doubleValue() * 100.0 / eligibleSuccessVol.doubleValue();
    double unknownPct = Math.max(0.0, 100.0 - coveragePct);
    Double paytmShare = classifiedVal.compareTo(BigDecimal.ZERO) > 0
        ? round2Pct(paytmVal.doubleValue() * 100.0 / classifiedVal.doubleValue()) : null;
    Double otherShare = classifiedVal.compareTo(BigDecimal.ZERO) > 0
        ? round2Pct(otherVal.doubleValue() * 100.0 / classifiedVal.doubleValue()) : null;
    return new ProviderMixSummary(
        paytmShare,
        otherShare,
        round2Pct(unknownPct),
        round2Pct(coveragePct),
        paytmCount,
        paytmVal.setScale(2, RoundingMode.HALF_UP)
    );
  }
}
