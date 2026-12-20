package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.SmartAnalyticsResponse;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.AnomalyAlert;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.ChannelReliability;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.FailureReasonStat;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.GrowthRecommendation;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.PaymentMixEconomics;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.PeakActivity;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse.PeriodComparison;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Computes period comparisons, failure diagnostics, anomaly alerts, peak activity,
 * and payment-mix growth recommendations strictly from persisted transaction records.
 */
@Service
public class AnalyticsService {

  private static final String STATUS_SUCCESS = "SUCCESS";
  private static final String STATUS_FAILED = "FAILED";

  private final TransactionRepository repo;
  private final PaymentMixAnalyticsService paymentMix;

  public AnalyticsService(TransactionRepository repo) {
    this(repo, null);
  }

  @Autowired
  public AnalyticsService(TransactionRepository repo, PaymentMixAnalyticsService paymentMix) {
    this.repo = repo;
    this.paymentMix = paymentMix != null ? paymentMix : new PaymentMixAnalyticsService(repo, null, null);
  }

  public SmartAnalyticsResponse getSmartAnalytics() {
    return getSmartAnalytics(Transaction.DEFAULT_DEMO_MERCHANT_ID);
  }

  public SmartAnalyticsResponse getSmartAnalytics(String merchantId) {
    String mid = (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();
    List<Transaction> receipts = repo.findByMerchantIdOrderByTransactionTimeDesc(mid).stream()
        .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .toList();
    List<Transaction> all = receipts.stream()
        .filter(t -> !"UNKNOWN".equalsIgnoreCase(t.getStatus()))
        .toList();
    LocalDate today = LocalDate.now();
    LocalDate latestTxDate = all.stream()
        .map(t -> t.getTransactionTime().toLocalDate())
        .max(LocalDate::compareTo)
        .orElse(today);
    LocalDate weeklyAnchor = filterDateRange(all, today.minusDays(6), today).isEmpty()
        ? latestTxDate
        : today;
    LocalDate monthlyAnchor = filterDateRange(all, today.minusDays(29), today).isEmpty()
        ? latestTxDate
        : today;

    PeriodComparison weekly = comparePeriods("Last 7 Days vs Previous 7 Days", all, weeklyAnchor, 7);
    PeriodComparison monthly = comparePeriods("Last 30 Days vs Previous 30 Days", all, monthlyAnchor, 30);

    List<ChannelReliability> channelReliability = computeChannelReliability(all);
    List<FailureReasonStat> failureReasons = computeFailureReasons(all);
    PeakActivity peakActivity = computePeakActivity(all);
    var mix = paymentMix.analyzeTransactions(mid, receipts);
    PaymentMixEconomics economics = computePaymentMixEconomics(all, mix.paytmPaymentSharePct());
    List<AnomalyAlert> anomalies = detectAnomalies(all);
    List<GrowthRecommendation> recommendations =
        buildRecommendations(channelReliability, failureReasons, peakActivity, economics);
    LocalDate anchoredWeekly = weeklyAnchor.equals(today) ? null : weeklyAnchor;
    LocalDate anchoredMonthly = monthlyAnchor.equals(today) ? null : monthlyAnchor;
    String summary = all.isEmpty()
        ? "No reported payment statuses. Success and failure rates are unavailable."
        : buildBusinessSummary(weekly, monthly, peakActivity, economics, failureReasons,
            anchoredWeekly, anchoredMonthly);
    if (receipts.size() > all.size()) {
      summary += " Excluded " + (receipts.size() - all.size()) + " receipts with unknown status.";
    }
    summary += " " + mix.paytmShareExplanation();

    return new SmartAnalyticsResponse(
        weekly,
        monthly,
        channelReliability,
        failureReasons,
        peakActivity,
        economics,
        anomalies,
        recommendations,
        summary
    );
  }

  private PeriodComparison comparePeriods(
      String label,
      List<Transaction> all,
      LocalDate anchorDate,
      int days) {
    LocalDate currentStart = anchorDate.minusDays(days - 1L);
    LocalDate prevStart = currentStart.minusDays(days);
    LocalDate prevEnd = currentStart.minusDays(1);

    List<Transaction> current = filterDateRange(all, currentStart, anchorDate);
    List<Transaction> previous = filterDateRange(all, prevStart, prevEnd);

    BigDecimal currentVol = sumSuccessfulAmount(current);
    BigDecimal prevVol = sumSuccessfulAmount(previous);
    double volumeChangePct = computePctChange(currentVol, prevVol);

    double currentRate = computeSuccessRate(current);
    double prevRate = computeSuccessRate(previous);
    double rateDelta = round1(currentRate - prevRate);

    return new PeriodComparison(
        label,
        currentVol,
        prevVol,
        volumeChangePct,
        currentRate,
        prevRate,
        rateDelta
    );
  }

  private List<ChannelReliability> computeChannelReliability(List<Transaction> all) {
    Map<String, List<Transaction>> byChannel = all.stream()
        .collect(Collectors.groupingBy(
            t -> t.getPaymentChannel() != null ? t.getPaymentChannel() : t.getPaymentMethod(),
            LinkedHashMap::new,
            Collectors.toList()
        ));

    return byChannel.entrySet().stream()
        .map(entry -> {
          List<Transaction> items = entry.getValue();
          String channel = entry.getKey();
          String method = items.get(0).getPaymentMethod();
          long total = items.size();
          long failed = items.stream()
              .filter(t -> STATUS_FAILED.equalsIgnoreCase(t.getStatus()))
              .count();
          double failPct = total == 0 ? 0.0 : round1(failed * 100.0 / total);

          BigDecimal successVol = sumSuccessfulAmount(items);
          BigDecimal feePaid = items.stream()
              .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
              .map(t -> safe(t.getFeeAmount()))
              .reduce(BigDecimal.ZERO, BigDecimal::add);

          String topReason = items.stream()
              .filter(t -> STATUS_FAILED.equalsIgnoreCase(t.getStatus()) && t.getFailureReason() != null)
              .collect(Collectors.groupingBy(Transaction::getFailureReason, Collectors.counting()))
              .entrySet().stream()
              .max(Map.Entry.comparingByValue())
              .map(Map.Entry::getKey)
              .orElse(failed > 0 ? "UNKNOWN" : "None");

          return new ChannelReliability(
              channel, method, total, failed, failPct, successVol, feePaid, topReason);
        })
        .sorted(Comparator.comparingDouble(ChannelReliability::failureRatePct).reversed())
        .toList();
  }

  private List<FailureReasonStat> computeFailureReasons(List<Transaction> all) {
    Map<String, List<Transaction>> byReason = all.stream()
        .filter(t -> STATUS_FAILED.equalsIgnoreCase(t.getStatus()))
        .collect(Collectors.groupingBy(
            t -> t.getFailureReason() != null ? t.getFailureReason() : "UNKNOWN"
        ));

    return byReason.entrySet().stream()
        .map(entry -> {
          long count = entry.getValue().size();
          BigDecimal lost = entry.getValue().stream()
              .map(Transaction::getAmount)
              .reduce(BigDecimal.ZERO, BigDecimal::add);
          return new FailureReasonStat(entry.getKey(), count, lost);
        })
        .sorted(Comparator.comparingLong(FailureReasonStat::count).reversed())
        .toList();
  }

  private PeakActivity computePeakActivity(List<Transaction> all) {
    if (all.isEmpty()) {
      return new PeakActivity("No data", 0, "No data", 0, "No data", BigDecimal.ZERO);
    }

    Map<Integer, Long> hourCounts = all.stream()
        .collect(Collectors.groupingBy(t -> t.getTransactionTime().getHour(), Collectors.counting()));
    Map.Entry<Integer, Long> peakHour = hourCounts.entrySet().stream()
        .max(Map.Entry.comparingByValue())
        .orElse(Map.entry(0, 0L));

    String hourWindow = String.format("%02d:00–%02d:00", peakHour.getKey(), (peakHour.getKey() + 1) % 24);

    Map<DayOfWeek, Long> dowCounts = all.stream()
        .collect(Collectors.groupingBy(t -> t.getTransactionTime().getDayOfWeek(), Collectors.counting()));
    Map.Entry<DayOfWeek, Long> peakDow = dowCounts.entrySet().stream()
        .max(Map.Entry.comparingByValue())
        .orElse(Map.entry(DayOfWeek.MONDAY, 0L));

    String peakDayName = peakDow.getKey().getDisplayName(TextStyle.FULL, Locale.ENGLISH);

    Map<LocalDate, BigDecimal> dailyVol = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .collect(Collectors.groupingBy(
            t -> t.getTransactionTime().toLocalDate(),
            TreeMap::new,
            Collectors.reducing(BigDecimal.ZERO, Transaction::getAmount, BigDecimal::add)
        ));

    Map.Entry<LocalDate, BigDecimal> highestDay = dailyVol.entrySet().stream()
        .max(Map.Entry.comparingByValue())
        .orElse(null);

    return new PeakActivity(
        hourWindow,
        peakHour.getValue(),
        peakDayName,
        peakDow.getValue(),
        highestDay != null ? highestDay.getKey().toString() : "No data",
        highestDay != null ? highestDay.getValue() : BigDecimal.ZERO
    );
  }

  private PaymentMixEconomics computePaymentMixEconomics(List<Transaction> all, Double providerShare) {
    List<Transaction> successful = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .toList();

    BigDecimal totalVol = sumSuccessfulAmount(successful);
    if (totalVol.compareTo(BigDecimal.ZERO) == 0) {
      return new PaymentMixEconomics(0.0, null, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    BigDecimal upiVol = successful.stream()
        .filter(t -> "UPI".equalsIgnoreCase(t.getPaymentMethod()))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    BigDecimal totalFees = successful.stream()
        .map(t -> safe(t.getFeeAmount()))
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    // Estimate monthly fee savings if 35% of fee-bearing non-UPI volume shifts to zero-MDR Paytm UPI.
    BigDecimal estimatedMonthlySavings = totalFees
        .divide(BigDecimal.valueOf(3), 2, RoundingMode.HALF_UP)
        .multiply(new BigDecimal("0.35"))
        .setScale(2, RoundingMode.HALF_UP);

    double upiShare = round1(upiVol.doubleValue() * 100.0 / totalVol.doubleValue());
    // The legacy DTO requires a number. The summary explains withheld shares.
    return new PaymentMixEconomics(upiShare, providerShare, totalFees, estimatedMonthlySavings);
  }

  private List<AnomalyAlert> detectAnomalies(List<Transaction> all) {
    List<AnomalyAlert> alerts = new ArrayList<>();
    if (all.isEmpty()) {
      return alerts;
    }

    // 1. Daily volume spikes (> mean + 1.5 * stddev)
    Map<LocalDate, BigDecimal> dailyVol = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .collect(Collectors.groupingBy(
            t -> t.getTransactionTime().toLocalDate(),
            TreeMap::new,
            Collectors.reducing(BigDecimal.ZERO, Transaction::getAmount, BigDecimal::add)
        ));

    if (dailyVol.size() >= 3) {
      double mean = dailyVol.values().stream().mapToDouble(BigDecimal::doubleValue).average().orElse(0);
      double variance = dailyVol.values().stream()
          .mapToDouble(v -> Math.pow(v.doubleValue() - mean, 2))
          .average()
          .orElse(0);
      double threshold = mean + 1.5 * Math.sqrt(variance);

      dailyVol.entrySet().stream()
          .filter(e -> e.getValue().doubleValue() > threshold)
          .max(Map.Entry.comparingByValue())
          .ifPresent(spike -> alerts.add(new AnomalyAlert(
              "VOLUME_SPIKE",
              "INFO",
              "Unusual daily volume spike on " + spike.getKey(),
              "Recorded ₹" + spike.getValue().setScale(0, RoundingMode.HALF_UP)
                  + " vs daily average of ₹" + Math.round(mean) + "."
          )));
    }

    // 2. High-failure days (days with >= 3 transactions and failure rate >= 30%)
    Map<LocalDate, List<Transaction>> byDate = all.stream()
        .collect(Collectors.groupingBy(t -> t.getTransactionTime().toLocalDate()));

    byDate.entrySet().stream()
        .filter(e -> e.getValue().size() >= 3)
        .forEach(e -> {
          long fails = e.getValue().stream()
              .filter(t -> STATUS_FAILED.equalsIgnoreCase(t.getStatus()))
              .count();
          double failRate = fails * 100.0 / e.getValue().size();
          if (failRate >= 30.0) {
            alerts.add(new AnomalyAlert(
                "FAILURE_CLUSTER",
                "WARN",
                "Elevated failure cluster on " + e.getKey(),
                fails + " of " + e.getValue().size() + " payments failed ("
                    + round1(failRate) + "% failure rate)."
            ));
          }
        });

    // 3. High-value outlier transaction (> 1.85x average successful ticket size)
    List<Transaction> successful = all.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .toList();
    if (!successful.isEmpty()) {
      double avgTicket = successful.stream()
          .mapToDouble(t -> t.getAmount().doubleValue())
          .average()
          .orElse(0);
      successful.stream()
          .filter(t -> t.getAmount().doubleValue() > avgTicket * 1.85)
          .max(Comparator.comparing(Transaction::getAmount))
          .ifPresent(outlier -> alerts.add(new AnomalyAlert(
              "HIGH_TICKET",
              "INFO",
              "High-value receipt: " + outlier.getReferenceId(),
              outlier.getCustomerLabel() + " paid ₹"
                  + outlier.getAmount().setScale(0, RoundingMode.HALF_UP)
                  + " via " + outlier.getPaymentChannel()
                  + " (avg ticket ₹" + Math.round(avgTicket) + ")."
          )));
    }

    return alerts.stream().limit(5).toList();
  }

  private List<GrowthRecommendation> buildRecommendations(
      List<ChannelReliability> reliability,
      List<FailureReasonStat> failureReasons,
      PeakActivity peak,
      PaymentMixEconomics economics) {
    List<GrowthRecommendation> recs = new ArrayList<>();

    reliability.stream().findFirst().ifPresent(worst -> {
      if (worst.failureRatePct() > 10.0) {
        recs.add(new GrowthRecommendation(
            "HIGH",
            "Shift fallback checkouts away from " + worst.paymentChannel(),
            "Recover lost conversion on high-failure channel",
            worst.paymentChannel() + " has a " + worst.failureRatePct()
                + "% failure rate (mainly " + worst.topFailureReason()
                + "). Prompt customers with Paytm UPI QR / Soundbox fallback on retry."
        ));
      }
    });

    if (economics.estimatedMonthlyFeeSavingsIfShift().compareTo(BigDecimal.ZERO) > 0) {
      recs.add(new GrowthRecommendation(
          "HIGH",
          "Optimize high-ticket mix & protect >₹2,000 digital checkouts",
          "Potential ₹" + economics.estimatedMonthlyFeeSavingsIfShift() + "/month fee optimization",
          "Recorded ₹" + economics.totalFeesPaid() + " in card/wallet/netbanking fees. "
              + "Use Paytm UPI EMI & Working Capital Credit via the AI Copilot to retain large payments digitally without surcharges."
      ));
    }

    if (!"No data".equals(peak.peakHourWindow())) {
      recs.add(new GrowthRecommendation(
          "MEDIUM",
          "Optimize peak window staffing & Soundbox alerts (" + peak.peakHourWindow() + ")",
          "Faster counter throughput during " + peak.peakHourTransactions() + " peak-hour orders",
          peak.peakDayOfWeek() + " and the " + peak.peakHourWindow()
              + " window drive your highest payment density. Instant Paytm Soundbox confirmation prevents queue delays."
      ));
    }

    failureReasons.stream()
        .filter(reason -> !"UNKNOWN".equals(reason.reason()))
        .findFirst().ifPresent(topReason -> recs.add(new GrowthRecommendation(
        "MEDIUM",
        "Address top failure driver: " + topReason.reason(),
        "Protect ₹" + topReason.lostVolume() + " in at-risk revenue",
        topReason.count() + " failed transactions were caused by " + topReason.reason()
            + ". Enable instant UPI retry links for failed card/netbanking attempts."
    )));

    return recs;
  }

  private String buildBusinessSummary(
      PeriodComparison weekly,
      PeriodComparison monthly,
      PeakActivity peak,
      PaymentMixEconomics economics,
      List<FailureReasonStat> failureReasons,
      LocalDate anchoredWeekly,
      LocalDate anchoredMonthly) {
    String weeklyDirection = weekly.volumeChangePct() >= 0 ? "up" : "down";
    String topFailure = failureReasons.isEmpty() ? "none" : failureReasons.get(0).reason();
    String weeklyAnchorNote = anchoredWeekly != null
        ? " (anchored to latest ledger date " + anchoredWeekly + ")"
        : "";
    String monthlyAnchorNote = anchoredMonthly != null
        ? " (anchored to latest ledger date " + anchoredMonthly + ")"
        : "";

    return String.format(
        "Over the last 7 days%s, successful volume is ₹%s (%s %.1f%% vs previous week) at a %.1f%% success rate. "
            + "Over the last 30 days%s, successful volume reached ₹%s. "
            + "UPI accounts for %.1f%% of successful volume, peak counter traffic occurs between %s on %ss, "
            + "and the top failure cause is %s.",
        weeklyAnchorNote,
        weekly.currentVolume().setScale(0, RoundingMode.HALF_UP),
        weeklyDirection,
        Math.abs(weekly.volumeChangePct()),
        weekly.currentSuccessRate(),
        monthlyAnchorNote,
        monthly.currentVolume().setScale(0, RoundingMode.HALF_UP),
        economics.upiVolumeSharePct(),
        peak.peakHourWindow(),
        peak.peakDayOfWeek(),
        topFailure
    );
  }

  private List<Transaction> filterDateRange(List<Transaction> all, LocalDate start, LocalDate end) {
    return all.stream()
        .filter(t -> {
          LocalDate d = t.getTransactionTime().toLocalDate();
          return !d.isBefore(start) && !d.isAfter(end);
        })
        .toList();
  }

  private BigDecimal sumSuccessfulAmount(List<Transaction> items) {
    return items.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private double computeSuccessRate(List<Transaction> items) {
    if (items.isEmpty()) {
      return 0.0;
    }
    long ok = items.stream().filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus())).count();
    return round1(ok * 100.0 / items.size());
  }

  private double computePctChange(BigDecimal current, BigDecimal previous) {
    if (previous.compareTo(BigDecimal.ZERO) == 0) {
      return current.compareTo(BigDecimal.ZERO) > 0 ? 100.0 : 0.0;
    }
    return round1(
        current.subtract(previous).doubleValue() * 100.0 / previous.doubleValue()
    );
  }

  private BigDecimal safe(BigDecimal value) {
    return value == null ? BigDecimal.ZERO : value;
  }

  private double round1(double val) {
    return Math.round(val * 10.0) / 10.0;
  }
}
