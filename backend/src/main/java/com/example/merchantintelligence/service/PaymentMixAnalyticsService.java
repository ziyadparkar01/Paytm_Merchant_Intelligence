package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentFlowStat;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMethodStat;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixAlert;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.dto.PaymentMixPayload.ProviderStat;
import com.example.merchantintelligence.dto.PaymentMixPayload.ShareTrend;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Computes payment-method distribution, explicit provider attribution coverage,
 * Paytm share among identifiable providers, and historical half-vs-half payment-mix
 * change alerts strictly from persisted merchant receipt transactions.
 */
@Service
public class PaymentMixAnalyticsService {

  public static final String CALCULATION_VERSION = "5.0.0";
  public static final double MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT = 30.0;
  public static final double MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT = 50.0;
  public static final int MIN_TXNS_PER_HALF_FOR_ALERTS = 5;
  public static final int MIN_TXNS_FOR_PROVIDER_SUCCESS_RATE = 3;
  private static final double SHIFT_THRESHOLD_PP = 5.0;
  private static final BigDecimal HUNDRED = new BigDecimal("100");
  private static final String SHARE_TREND_DISCLOSURE =
      "Observed within this uploaded statement only. Not a forecast, not proof of cash switching, "
          + "and not evidence that any intervention caused the change.";

  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final ConsentService consentService;

  public PaymentMixAnalyticsService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      ConsentService consentService) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.consentService = consentService;
  }

  public PaymentMixReport analyzeForOwner(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    return analyzeMerchant(user.getActiveMerchantId());
  }

  public PaymentMixReport analyzeMerchant(String merchantId) {
    String mid = (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();
    List<Transaction> raw = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    return analyzeTransactions(mid, raw);
  }

  public PaymentMixReport analyzeTransactions(String merchantId, List<Transaction> rawTransactions) {
    String mid = (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();

    List<Transaction> collections = rawTransactions == null
        ? List.of()
        : rawTransactions.stream()
            .filter(Objects::nonNull)
            .filter(t -> !isConsumerOutgoing(t))
            .toList();

    long totalVolumeCount = collections.size();
    long successfulCount = 0;
    BigDecimal totalValueInr = BigDecimal.ZERO;
    BigDecimal eligibleValueInr = BigDecimal.ZERO;

    Map<String, MethodAccumulator> methodMap = new LinkedHashMap<>();
    Map<PaymentProvider, ProviderAccumulator> providerMap = new EnumMap<>(PaymentProvider.class);
    for (PaymentProvider p : PaymentProvider.values()) {
      providerMap.put(p, new ProviderAccumulator());
    }
    Map<PaymentFlow, MethodAccumulator> flowMap = new EnumMap<>(PaymentFlow.class);
    for (PaymentFlow f : PaymentFlow.values()) {
      flowMap.put(f, new MethodAccumulator());
    }

    for (Transaction tx : collections) {
      BigDecimal amount = safePositiveAmount(tx.getAmount());
      boolean isSuccess = "SUCCESS".equalsIgnoreCase(tx.getStatus());
      boolean isFailed = "FAILED".equalsIgnoreCase(tx.getStatus());

      totalValueInr = totalValueInr.add(amount);
      if (isSuccess) {
        successfulCount++;
        eligibleValueInr = eligibleValueInr.add(amount);
      }

      String method = normalizeMethod(tx.getPaymentMethod());
      MethodAccumulator ma = methodMap.computeIfAbsent(method, k -> new MethodAccumulator());
      ma.count++;
      ma.valueInr = ma.valueInr.add(amount);
      if (isSuccess) {
        ma.successCount++;
        ma.successfulValueInr = ma.successfulValueInr.add(amount);
      } else if (isFailed) {
        ma.failedCount++;
      }

      PaymentProvider provider = PaymentProvider.parseExplicit(tx.getPaymentProvider());
      ProviderAccumulator pa = providerMap.get(provider);
      pa.count++;
      pa.valueInr = pa.valueInr.add(amount);
      if (isSuccess) {
        pa.successCount++;
        pa.eligibleValueInr = pa.eligibleValueInr.add(amount);
      }

      PaymentFlow flow = PaymentFlow.parseExplicit(tx.getPaymentFlow());
      MethodAccumulator fa = flowMap.get(flow);
      fa.count++;
      fa.valueInr = fa.valueInr.add(amount);
      if (isSuccess) {
        fa.successCount++;
        fa.successfulValueInr = fa.successfulValueInr.add(amount);
      } else if (isFailed) {
        fa.failedCount++;
      }
    }

    BigDecimal totalValueScaled = totalValueInr.setScale(2, RoundingMode.HALF_UP);
    BigDecimal eligibleValueScaled = eligibleValueInr.setScale(2, RoundingMode.HALF_UP);
    BigDecimal avgTicketInr = totalVolumeCount > 0
        ? totalValueScaled.divide(BigDecimal.valueOf(totalVolumeCount), 2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    List<PaymentMethodStat> methodStats = buildMethodStats(
        methodMap, totalVolumeCount, totalValueScaled);
    List<ProviderStat> providerStats = buildProviderStats(
        providerMap, totalVolumeCount, totalValueScaled, eligibleValueScaled);
    List<PaymentFlowStat> flowStats = buildFlowStats(flowMap, totalVolumeCount, totalValueScaled);
    List<String> flowOpportunities = buildFlowOpportunityIndicators(flowStats, totalVolumeCount);

    ProviderAccumulator unknownAcc = providerMap.get(PaymentProvider.UNKNOWN);
    ProviderAccumulator paytmAcc = providerMap.get(PaymentProvider.PAYTM);

    long classifiedCount = totalVolumeCount - unknownAcc.count;
    BigDecimal classifiedEligibleValueInr = eligibleValueScaled
        .subtract(unknownAcc.eligibleValueInr)
        .setScale(2, RoundingMode.HALF_UP);
    BigDecimal paytmEligibleValueInr = paytmAcc.eligibleValueInr.setScale(2, RoundingMode.HALF_UP);
    BigDecimal unknownEligibleValueInr = unknownAcc.eligibleValueInr.setScale(2, RoundingMode.HALF_UP);

    double providerValueCoveragePct = pctBigDecimal(classifiedEligibleValueInr, eligibleValueScaled);
    double providerCountCoveragePct = pctLong(classifiedCount, totalVolumeCount);

    Double paytmPaymentSharePct = null;
    Double otherProviderSharePct = null;
    String paytmShareExplanation;

    if (classifiedEligibleValueInr.compareTo(BigDecimal.ZERO) == 0) {
      paytmShareExplanation =
          "Paytm payment share is unavailable because no successful transactions have an identifiable payment provider (0.0% provider attribution coverage).";
    } else if (providerValueCoveragePct < MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT) {
      paytmShareExplanation = String.format(
          Locale.ROOT,
          "Paytm payment share is withheld because provider attribution coverage is %.2f%% (below the %.1f%% minimum threshold).",
          providerValueCoveragePct,
          MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT);
    } else {
      paytmPaymentSharePct = pctBigDecimal(paytmEligibleValueInr, classifiedEligibleValueInr);
      BigDecimal otherEligible = classifiedEligibleValueInr.subtract(paytmEligibleValueInr);
      otherProviderSharePct = pctBigDecimal(otherEligible, classifiedEligibleValueInr);
      paytmShareExplanation = String.format(
          Locale.ROOT,
          "Paytm accounts for %.2f%% of identifiable eligible transaction value (₹%s of ₹%s classified; %.2f%% provider value coverage).",
          paytmPaymentSharePct,
          paytmEligibleValueInr.toPlainString(),
          classifiedEligibleValueInr.toPlainString(),
          providerValueCoveragePct);
    }

    Double paytmCountSharePct = (classifiedCount > 0 && providerCountCoveragePct >= MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT)
        ? pctLong(paytmAcc.count, classifiedCount)
        : null;

    double unknownProviderSharePct = eligibleValueScaled.compareTo(BigDecimal.ZERO) > 0
        ? pctBigDecimal(unknownEligibleValueInr, eligibleValueScaled)
        : pctLong(unknownAcc.count, totalVolumeCount);

    List<PaymentMixAlert> alerts = detectHistoricalMixChanges(collections);
    List<String> dataQualityNotes = buildDataQualityNotes(
        totalVolumeCount,
        eligibleValueScaled,
        providerValueCoveragePct,
        providerCountCoveragePct,
        unknownAcc.count);

    return new PaymentMixReport(
        mid,
        totalVolumeCount,
        successfulCount,
        totalValueScaled,
        eligibleValueScaled,
        eligibleValueScaled,
        avgTicketInr,
        classifiedEligibleValueInr,
        classifiedCount,
        providerValueCoveragePct,
        providerCountCoveragePct,
        paytmPaymentSharePct,
        paytmShareExplanation,
        paytmCountSharePct,
        otherProviderSharePct,
        unknownProviderSharePct,
        methodStats,
        providerStats,
        flowStats,
        flowOpportunities,
        alerts,
        dataQualityNotes,
        "6.0.0",
        LocalDateTime.now(),
        CaptureHoldAnalysis.summarize(collections),
        buildShareTrend(collections));
  }

  private List<PaymentFlowStat> buildFlowStats(
      Map<PaymentFlow, MethodAccumulator> flowMap,
      long totalVolumeCount,
      BigDecimal totalValueScaled) {
    List<PaymentFlowStat> out = new ArrayList<>();
    for (Map.Entry<PaymentFlow, MethodAccumulator> entry : flowMap.entrySet()) {
      MethodAccumulator acc = entry.getValue();
      if (acc.count == 0) continue;
      BigDecimal val = acc.valueInr.setScale(2, RoundingMode.HALF_UP);
      Double succPct = acc.count >= 3 ? pctLong(acc.successCount, acc.count) : null;
      Double failPct = acc.count >= 3 ? pctLong(acc.failedCount, acc.count) : null;
      String hint = switch (entry.getKey()) {
        case QR -> "In-store QR acceptance flow (candidate for Dynamic QR / Soundbox retention)";
        case POS_CARD_MACHINE -> "Card terminal / POS flow (candidate for Paytm All-in-One POS / EMI)";
        case PAYMENT_LINK -> "Remote Payment Link flow (candidate for Paytm Payment Links)";
        case PG_CHECKOUT -> "Online Payment Gateway checkout (candidate for Paytm PG / Super Router)";
        case OTHER_CHANNEL -> "Explicitly tagged alternate acceptance channel";
        case UNKNOWN -> "Checkout flow not explicitly identified in source data";
      };
      out.add(new PaymentFlowStat(
          entry.getKey().name(), acc.count, acc.successCount, acc.failedCount,
          val, pctBigDecimal(val, totalValueScaled), pctLong(acc.count, totalVolumeCount),
          succPct, failPct, hint));
    }
    return out;
  }

  private List<String> buildFlowOpportunityIndicators(List<PaymentFlowStat> flows, long totalCount) {
    if (totalCount == 0 || flows.isEmpty()) return List.of();
    List<String> indicators = new ArrayList<>();
    long unknownCount = flows.stream()
        .filter(f -> PaymentFlow.UNKNOWN.name().equals(f.paymentFlow()))
        .mapToLong(PaymentFlowStat::count).sum();
    if (unknownCount == totalCount) {
      indicators.add("Payment flow is UNKNOWN across all rows; checkout surface opportunities cannot be established without explicit flow data.");
      return indicators;
    }
    for (PaymentFlowStat f : flows) {
      if (PaymentFlow.UNKNOWN.name().equals(f.paymentFlow())) continue;
      if (f.failureRatePct() != null && f.failureRatePct() >= 10.0) {
        indicators.add(f.paymentFlow() + " flow shows " + f.failureRatePct() + "% failure rate across " + f.count() + " txns.");
      } else if (f.valueSharePct() >= 25.0) {
        indicators.add(f.paymentFlow() + " accounts for " + f.valueSharePct() + "% of observed payment value.");
      }
    }
    return indicators;
  }

  private List<PaymentMethodStat> buildMethodStats(
      Map<String, MethodAccumulator> methodMap,
      long totalVolumeCount,
      BigDecimal totalValueScaled) {
    return methodMap.entrySet().stream()
        .map(entry -> {
          String method = entry.getKey();
          MethodAccumulator acc = entry.getValue();
          BigDecimal val = acc.valueInr.setScale(2, RoundingMode.HALF_UP);
          BigDecimal succVal = acc.successfulValueInr.setScale(2, RoundingMode.HALF_UP);
          return new PaymentMethodStat(
              method,
              acc.count,
              acc.successCount,
              acc.failedCount,
              val,
              succVal,
              pctBigDecimal(val, totalValueScaled),
              pctLong(acc.count, totalVolumeCount),
              pctLong(acc.successCount, acc.count),
              pctLong(acc.failedCount, acc.count));
        })
        .sorted(Comparator.comparing(PaymentMethodStat::valueInr).reversed()
            .thenComparing(Comparator.comparingLong(PaymentMethodStat::count).reversed()))
        .toList();
  }

  private List<ProviderStat> buildProviderStats(
      Map<PaymentProvider, ProviderAccumulator> providerMap,
      long totalVolumeCount,
      BigDecimal totalValueScaled,
      BigDecimal eligibleValueScaled) {
    List<ProviderStat> stats = new ArrayList<>(PaymentProvider.values().length);
    for (PaymentProvider provider : PaymentProvider.values()) {
      ProviderAccumulator acc = providerMap.get(provider);
      BigDecimal val = acc.valueInr.setScale(2, RoundingMode.HALF_UP);
      BigDecimal eligVal = acc.eligibleValueInr.setScale(2, RoundingMode.HALF_UP);
      Double successRatePct = acc.count >= MIN_TXNS_FOR_PROVIDER_SUCCESS_RATE
          ? pctLong(acc.successCount, acc.count)
          : null;
      String note = acc.count >= MIN_TXNS_FOR_PROVIDER_SUCCESS_RATE
          ? "Observed across " + acc.count + " transaction(s)."
          : "Unavailable (requires at least " + MIN_TXNS_FOR_PROVIDER_SUCCESS_RATE
              + " transactions; observed " + acc.count + ").";

      stats.add(new ProviderStat(
          provider.name(),
          acc.count,
          acc.successCount,
          val,
          eligVal,
          pctBigDecimal(val, totalValueScaled),
          pctBigDecimal(eligVal, eligibleValueScaled),
          pctLong(acc.count, totalVolumeCount),
          successRatePct,
          note));
    }
    return stats;
  }

  private List<PaymentMixAlert> detectHistoricalMixChanges(List<Transaction> collections) {
    List<Transaction> timed = collections.stream()
        .filter(t -> t.getTransactionTime() != null)
        .sorted(Comparator.comparing(Transaction::getTransactionTime)
            .thenComparing(t -> t.getReferenceId() == null ? "" : t.getReferenceId()))
        .toList();

    if (timed.size() < MIN_TXNS_PER_HALF_FOR_ALERTS * 2) {
      return List.of();
    }

    int mid = timed.size() / 2;
    List<Transaction> earlier = timed.subList(0, mid);
    List<Transaction> recent = timed.subList(mid, timed.size());
    if (earlier.size() < MIN_TXNS_PER_HALF_FOR_ALERTS || recent.size() < MIN_TXNS_PER_HALF_FOR_ALERTS) {
      return List.of();
    }

    String comparisonPeriod = buildComparisonPeriodLabel(earlier, recent);
    HalfSummary earlierSummary = summarizeHalf(earlier);
    HalfSummary recentSummary = summarizeHalf(recent);

    List<PaymentMixAlert> alerts = new ArrayList<>();

    // Provider-share change detection requires >= 50% coverage in both halves.
    if (earlierSummary.coveragePct >= MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT
        && recentSummary.coveragePct >= MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT
        && earlierSummary.paytmSharePct != null
        && recentSummary.paytmSharePct != null) {

      double paytmDeltaPp = round2(recentSummary.paytmSharePct - earlierSummary.paytmSharePct);
      if (paytmDeltaPp <= -SHIFT_THRESHOLD_PP) {
        alerts.add(new PaymentMixAlert(
            "DECLINING_PAYTM_SHARE",
            paytmDeltaPp <= -15.0 ? "HIGH" : "MEDIUM",
            "Paytm payment share declined in recent transactions",
            String.format(
                Locale.ROOT,
                "Identifiable Paytm eligible value share moved from %.2f%% to %.2f%% (%+.2f pp) across %d earlier vs %d recent transactions.",
                earlierSummary.paytmSharePct,
                recentSummary.paytmSharePct,
                paytmDeltaPp,
                earlier.size(),
                recent.size()),
            comparisonPeriod,
            CALCULATION_VERSION));
      }

      if (earlierSummary.otherProviderSharePct != null && recentSummary.otherProviderSharePct != null) {
        double competitorDeltaPp = round2(
            recentSummary.otherProviderSharePct - earlierSummary.otherProviderSharePct);
        if (competitorDeltaPp >= SHIFT_THRESHOLD_PP) {
          alerts.add(new PaymentMixAlert(
              "INCREASING_COMPETITOR_SHARE",
              competitorDeltaPp >= 15.0 ? "HIGH" : "MEDIUM",
              "Non-Paytm provider share increased in recent transactions",
              String.format(
                  Locale.ROOT,
                  "Non-Paytm identifiable provider share moved from %.2f%% to %.2f%% (%+.2f pp) across %d earlier vs %d recent transactions.",
                  earlierSummary.otherProviderSharePct,
                  recentSummary.otherProviderSharePct,
                  competitorDeltaPp,
                  earlier.size(),
                  recent.size()),
              comparisonPeriod,
              CALCULATION_VERSION));
        }
      }
    }

    // UPI vs Card mix shifts (when provider coverage >= 50% or method data is present across both halves)
    if (earlierSummary.coveragePct >= MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT
        && recentSummary.coveragePct >= MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT) {
      double upiDeltaPp = round2(recentSummary.upiSharePct - earlierSummary.upiSharePct);
      double cardDeltaPp = round2(recentSummary.cardSharePct - earlierSummary.cardSharePct);
      if (Math.abs(upiDeltaPp) >= SHIFT_THRESHOLD_PP || Math.abs(cardDeltaPp) >= SHIFT_THRESHOLD_PP) {
        alerts.add(new PaymentMixAlert(
            "UPI_VS_CARD_SHIFT",
            (Math.abs(upiDeltaPp) >= 15.0 || Math.abs(cardDeltaPp) >= 15.0) ? "HIGH" : "MEDIUM",
            "UPI vs Card payment-method mix shifted",
            String.format(
                Locale.ROOT,
                "UPI share changed %.2f%% -> %.2f%% (%+.2f pp); CARD share changed %.2f%% -> %.2f%% (%+.2f pp).",
                earlierSummary.upiSharePct,
                recentSummary.upiSharePct,
                upiDeltaPp,
                earlierSummary.cardSharePct,
                recentSummary.cardSharePct,
                cardDeltaPp),
            comparisonPeriod,
            CALCULATION_VERSION));
      }

      // Method-specific failure rate increases (>= +5.0 pp)
      for (Map.Entry<String, MethodFailureStats> entry : recentSummary.methodFailures.entrySet()) {
        String method = entry.getKey();
        MethodFailureStats recStat = entry.getValue();
        MethodFailureStats earStat = earlierSummary.methodFailures.get(method);
        if (earStat != null && earStat.count >= 2 && recStat.count >= 2) {
          double deltaFailPp = round2(recStat.failureRatePct - earStat.failureRatePct);
          if (deltaFailPp >= SHIFT_THRESHOLD_PP) {
            alerts.add(new PaymentMixAlert(
                "METHOD_FAILURE_INCREASE_" + method,
                deltaFailPp >= 15.0 ? "HIGH" : "MEDIUM",
                method + " failure rate increased in recent transactions",
                String.format(
                    Locale.ROOT,
                    "%s failure rate rose from %.2f%% (%d/%d) to %.2f%% (%d/%d) (%+.2f pp).",
                    method,
                    earStat.failureRatePct,
                    earStat.failedCount,
                    earStat.count,
                    recStat.failureRatePct,
                    recStat.failedCount,
                    recStat.count,
                    deltaFailPp),
                comparisonPeriod,
                CALCULATION_VERSION));
          }
        }
      }
    }

    return alerts;
  }

  /**
   * First-class Hold signal: the observed direction of identifiable Paytm share between the earlier
   * and recent halves of one uploaded statement. Deliberately conservative — withheld unless each
   * half has enough dated receipts and explicit provider coverage.
   */
  private ShareTrend buildShareTrend(List<Transaction> collections) {
    List<Transaction> timed = collections.stream()
        .filter(t -> t.getTransactionTime() != null)
        .sorted(Comparator.comparing(Transaction::getTransactionTime)
            .thenComparing(t -> t.getReferenceId() == null ? "" : t.getReferenceId()))
        .toList();
    int minimum = MIN_TXNS_PER_HALF_FOR_ALERTS * 2;
    if (timed.size() < minimum) {
      return insufficientShareTrend("At least " + minimum
          + " dated receipts are required to compare Paytm share across the statement.");
    }
    int mid = timed.size() / 2;
    List<Transaction> earlier = timed.subList(0, mid);
    List<Transaction> recent = timed.subList(mid, timed.size());
    HalfSummary before = summarizeHalf(earlier);
    HalfSummary after = summarizeHalf(recent);
    if (before.coveragePct < MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT
        || after.coveragePct < MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT
        || before.paytmSharePct() == null || after.paytmSharePct() == null) {
      return insufficientShareTrend("Explicit provider coverage is below "
          + MIN_PROVIDER_COVERAGE_FOR_ALERTS_PCT + "% in one or both halves of the statement.");
    }
    double changePp = round2(after.paytmSharePct() - before.paytmSharePct());
    String status = changePp <= -SHIFT_THRESHOLD_PP ? "DECLINING"
        : changePp >= SHIFT_THRESHOLD_PP ? "IMPROVING" : "STABLE";
    String evidence = String.format(
        Locale.ROOT,
        "Identifiable Paytm share moved from %.2f%% to %.2f%% (%+.2f pp) across %d earlier and %d recent receipts.",
        before.paytmSharePct(), after.paytmSharePct(), changePp, earlier.size(), recent.size());
    return new ShareTrend(status, before.paytmSharePct(), after.paytmSharePct(), changePp,
        buildComparisonPeriodLabel(earlier, recent), evidence, SHARE_TREND_DISCLOSURE);
  }

  private static ShareTrend insufficientShareTrend(String reason) {
    return new ShareTrend("INSUFFICIENT_DATA", null, null, null, reason, reason, SHARE_TREND_DISCLOSURE);
  }

  private HalfSummary summarizeHalf(List<Transaction> txns) {
    BigDecimal eligibleVal = BigDecimal.ZERO;
    BigDecimal classifiedEligibleVal = BigDecimal.ZERO;
    BigDecimal paytmEligibleVal = BigDecimal.ZERO;
    BigDecimal totalVal = BigDecimal.ZERO;
    BigDecimal upiVal = BigDecimal.ZERO;
    BigDecimal cardVal = BigDecimal.ZERO;
    long classifiedCount = 0;

    Map<String, long[]> methodCounts = new LinkedHashMap<>();

    for (Transaction t : txns) {
      BigDecimal amt = safePositiveAmount(t.getAmount());
      boolean isSuccess = "SUCCESS".equalsIgnoreCase(t.getStatus());
      boolean isFailed = "FAILED".equalsIgnoreCase(t.getStatus());
      String method = normalizeMethod(t.getPaymentMethod());
      PaymentProvider provider = PaymentProvider.parseExplicit(t.getPaymentProvider());

      totalVal = totalVal.add(amt);
      if ("UPI".equals(method)) {
        upiVal = upiVal.add(amt);
      } else if ("CARD".equals(method)) {
        cardVal = cardVal.add(amt);
      }

      if (provider != PaymentProvider.UNKNOWN) {
        classifiedCount++;
      }

      if (isSuccess) {
        eligibleVal = eligibleVal.add(amt);
        if (provider != PaymentProvider.UNKNOWN) {
          classifiedEligibleVal = classifiedEligibleVal.add(amt);
          if (provider == PaymentProvider.PAYTM) {
            paytmEligibleVal = paytmEligibleVal.add(amt);
          }
        }
      }

      long[] counts = methodCounts.computeIfAbsent(method, k -> new long[2]);
      counts[0]++;
      if (isFailed) {
        counts[1]++;
      }
    }

    double coveragePct = eligibleVal.compareTo(BigDecimal.ZERO) > 0
        ? pctBigDecimal(classifiedEligibleVal, eligibleVal)
        : pctLong(classifiedCount, txns.size());

    Double paytmSharePct = classifiedEligibleVal.compareTo(BigDecimal.ZERO) > 0
        ? pctBigDecimal(paytmEligibleVal, classifiedEligibleVal)
        : null;
    Double otherSharePct = classifiedEligibleVal.compareTo(BigDecimal.ZERO) > 0
        ? pctBigDecimal(classifiedEligibleVal.subtract(paytmEligibleVal), classifiedEligibleVal)
        : null;

    double upiSharePct = pctBigDecimal(upiVal, totalVal);
    double cardSharePct = pctBigDecimal(cardVal, totalVal);

    Map<String, MethodFailureStats> methodFailures = new LinkedHashMap<>();
    for (Map.Entry<String, long[]> entry : methodCounts.entrySet()) {
      long count = entry.getValue()[0];
      long failed = entry.getValue()[1];
      methodFailures.put(
          entry.getKey(),
          new MethodFailureStats(count, failed, pctLong(failed, count)));
    }

    return new HalfSummary(
        coveragePct,
        paytmSharePct,
        otherSharePct,
        upiSharePct,
        cardSharePct,
        methodFailures);
  }

  private String buildComparisonPeriodLabel(List<Transaction> earlier, List<Transaction> recent) {
    LocalDate eStart = earlier.get(0).getTransactionTime().toLocalDate();
    LocalDate eEnd = earlier.get(earlier.size() - 1).getTransactionTime().toLocalDate();
    LocalDate rStart = recent.get(0).getTransactionTime().toLocalDate();
    LocalDate rEnd = recent.get(recent.size() - 1).getTransactionTime().toLocalDate();
    return eStart + ".." + eEnd + " vs " + rStart + ".." + rEnd;
  }

  private List<String> buildDataQualityNotes(
      long totalVolumeCount,
      BigDecimal eligibleValueScaled,
      double providerValueCoveragePct,
      double providerCountCoveragePct,
      long unknownCount) {
    List<String> notes = new ArrayList<>();
    if (totalVolumeCount == 0) {
      notes.add("No merchant collection transactions observed after filtering consumer outgoing transfers.");
      return notes;
    }
    if (eligibleValueScaled.compareTo(BigDecimal.ZERO) == 0) {
      notes.add("No successful (SUCCESS) collection transactions observed; eligible value is ₹0.00.");
    }
    if (unknownCount > 0) {
      notes.add(String.format(
          Locale.ROOT,
          "%d of %d transaction(s) have UNKNOWN payment provider (value coverage: %.2f%%, count coverage: %.2f%%).",
          unknownCount,
          totalVolumeCount,
          providerValueCoveragePct,
          providerCountCoveragePct));
    }
    if (providerValueCoveragePct < MIN_PROVIDER_COVERAGE_FOR_SHARE_PCT) {
      notes.add("Provider coverage is below 30.0%; Paytm share is withheld rather than inferred from UPI method.");
    }
    notes.add("Provider attribution uses only explicit source/manual tags and never infers provider from paymentMethod == UPI.");
    return notes;
  }

  static boolean isConsumerOutgoing(Transaction t) {
    if (t == null) {
      return false;
    }
    if (t.getPaymentChannel() != null) {
      String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
      if (ch.endsWith("_PAID") || ch.endsWith("_DEBIT") || ch.endsWith("_SENT")) {
        return true;
      }
    }
    String label = t.getCustomerLabel();
    if (label != null && label.trim().toLowerCase(Locale.ROOT).startsWith("paid to ")) {
      String mid = t.getMerchantId();
      boolean isMerchantLedger = mid != null && (mid.startsWith("MERCH")
          || mid.startsWith("PAYTM")
          || mid.startsWith("rzp_")
          || mid.equalsIgnoreCase(Transaction.DEFAULT_DEMO_MERCHANT_ID));
      return !isMerchantLedger;
    }
    return false;
  }

  private static String normalizeMethod(String raw) {
    if (raw == null || raw.isBlank()) {
      return "UNKNOWN";
    }
    return raw.trim().toUpperCase(Locale.ROOT);
  }

  private static BigDecimal safePositiveAmount(BigDecimal amount) {
    if (amount == null || amount.compareTo(BigDecimal.ZERO) < 0) {
      return BigDecimal.ZERO;
    }
    return amount;
  }

  private static double pctBigDecimal(BigDecimal part, BigDecimal whole) {
    if (part == null || whole == null || whole.compareTo(BigDecimal.ZERO) <= 0) {
      return 0.0;
    }
    return part.multiply(HUNDRED)
        .divide(whole, 2, RoundingMode.HALF_UP)
        .doubleValue();
  }

  private static double pctLong(long part, long whole) {
    if (whole <= 0) {
      return 0.0;
    }
    return BigDecimal.valueOf(part)
        .multiply(HUNDRED)
        .divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP)
        .doubleValue();
  }

  private static double round2(double value) {
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
  }

  private static final class MethodAccumulator {
    long count;
    long successCount;
    long failedCount;
    BigDecimal valueInr = BigDecimal.ZERO;
    BigDecimal successfulValueInr = BigDecimal.ZERO;
  }

  private static final class ProviderAccumulator {
    long count;
    long successCount;
    BigDecimal valueInr = BigDecimal.ZERO;
    BigDecimal eligibleValueInr = BigDecimal.ZERO;
  }

  private record MethodFailureStats(long count, long failedCount, double failureRatePct) {
  }

  private record HalfSummary(
      double coveragePct,
      Double paytmSharePct,
      Double otherProviderSharePct,
      double upiSharePct,
      double cardSharePct,
      Map<String, MethodFailureStats> methodFailures) {
  }
}
