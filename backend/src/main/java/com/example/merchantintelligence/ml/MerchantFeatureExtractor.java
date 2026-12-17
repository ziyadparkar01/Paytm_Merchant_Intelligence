package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Deterministically extracts anonymized 16-feature numerical vectors and data-quality
 * diagnostics from merchant transactions. Zero raw customer names, phones, emails, or
 * UPI VPAs leave this extractor.
 */
@Component
public class MerchantFeatureExtractor {

  private static final double HIGH_TICKET_THRESHOLD = 2000.0;
  private static final LocalDateTime DETERMINISTIC_FALLBACK_TIME = LocalDateTime.of(2026, 1, 1, 12, 0);

  public MerchantFeatures extract(List<Transaction> transactions) {
    if (transactions == null || transactions.isEmpty()) {
      return new MerchantFeatures(
          0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
          0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false,
          0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0);
    }

    // Determine deterministic reference clock from latest valid timestamp in ledger
    LocalDateTime maxTime = null;
    LocalDateTime minTime = null;
    int missingTimestampCount = 0;
    for (Transaction tx : transactions) {
      if (tx == null) {
        continue;
      }
      LocalDateTime t = tx.getTransactionTime();
      if (t == null) {
        missingTimestampCount++;
      } else {
        if (minTime == null || t.isBefore(minTime)) {
          minTime = t;
        }
        if (maxTime == null || t.isAfter(maxTime)) {
          maxTime = t;
        }
      }
    }
    LocalDateTime fallbackTime = maxTime != null ? maxTime : DETERMINISTIC_FALLBACK_TIME;

    List<Double> allAmounts = new ArrayList<>(transactions.size());
    double totalSuccessVol = 0.0;
    double upiVol = 0.0;
    double nonUpiVol = 0.0;
    double pendingSettlementInr = 0.0;
    int pendingSettlementCount = 0;

    int upiCount = 0;
    int cardOtherCount = 0;
    int highTicketCount = 0;
    int highTicketFailed = 0;
    int failedCount = 0;
    int cancelledAbandonedCount = 0;
    int invalidAmountCount = 0;
    int missingSettledAtCount = 0;

    double settlementDelayHoursSum = 0.0;
    int settledDelaySamples = 0;

    byte[] salt = new byte[16];
    new SecureRandom().nextBytes(salt);
    Map<String, Integer> hashedCustomerCounts = new HashMap<>();
    Set<String> seenRefIds = new HashSet<>();
    Set<String> seenFingerprints = new HashSet<>();
    int duplicateCount = 0;

    List<Transaction> validTimedTx = new ArrayList<>(transactions.size());

    for (Transaction tx : transactions) {
      if (tx == null) {
        invalidAmountCount++;
        continue;
      }
      double amount = parsePositiveFiniteAmount(tx.getAmount());
      if (amount <= 0.0) {
        invalidAmountCount++;
        continue;
      }
      String refKey = tx.getReferenceId() == null ? "" : tx.getReferenceId().trim().toUpperCase(Locale.ROOT);
      String timeMin = tx.getTransactionTime() != null
          ? tx.getTransactionTime().truncatedTo(ChronoUnit.MINUTES).toString()
          : "NO_TIME";
      String custKey = tx.getCustomerLabel() == null ? "" : tx.getCustomerLabel().trim().toUpperCase(Locale.ROOT);
      String fingerprint = safeUpper(tx.getPaymentMethod()) + "|" + Math.round(amount * 100.0)
          + "|" + timeMin + "|" + custKey;
      boolean dupRef = !refKey.isEmpty() && !seenRefIds.add(refKey);
      boolean dupContent = tx.getTransactionTime() != null && !seenFingerprints.add(fingerprint);
      if (dupRef || dupContent) {
        duplicateCount++;
      }
      allAmounts.add(amount);
      validTimedTx.add(tx);

      LocalDateTime txTime = tx.getTransactionTime() != null ? tx.getTransactionTime() : fallbackTime;

      String method = safeUpper(tx.getPaymentMethod());
      boolean isUpi = "UPI".equals(method);
      if (isUpi) {
        upiCount++;
      } else {
        cardOtherCount++;
      }

      boolean isHighTicket = amount > HIGH_TICKET_THRESHOLD;
      if (isHighTicket) {
        highTicketCount++;
      }

      String status = safeUpper(tx.getStatus());
      String failureReason = safeUpper(tx.getFailureReason());
      if ("SUCCESS".equals(status)) {
        totalSuccessVol += amount;
        if (isUpi) {
          upiVol += amount;
        } else {
          nonUpiVol += amount;
        }
        String settlementStatus = safeUpper(tx.getSettlementStatus());
        if ("PENDING_SETTLEMENT".equals(settlementStatus) || "DISCREPANCY".equals(settlementStatus)) {
          pendingSettlementInr += amount;
          pendingSettlementCount++;
        }
        if (tx.getSettledAt() != null && !tx.getSettledAt().isBefore(txTime)) {
          long rawHours = Math.max(1L, Duration.between(txTime, tx.getSettledAt()).toHours());
          settlementDelayHoursSum += Math.min(240.0, rawHours);
          settledDelaySamples++;
        } else {
          missingSettledAtCount++;
          if ("PENDING_SETTLEMENT".equals(settlementStatus)) {
            long ageHours = Math.max(24L, Duration.between(txTime, fallbackTime).toHours());
            settlementDelayHoursSum += Math.min(120.0, ageHours);
            settledDelaySamples++;
          }
        }
      } else if ("FAILED".equals(status)) {
        if (isHighTicket) {
          highTicketFailed++;
        }
        if (isCancelledOrAbandoned(failureReason)) {
          cancelledAbandonedCount++;
        } else {
          failedCount++;
        }
      }

      String label = tx.getCustomerLabel();
      if (label != null && !label.isBlank() && !"CSV Transaction".equalsIgnoreCase(label.trim())) {
        String digest = saltedHash(salt, label.trim().toLowerCase(Locale.ROOT));
        hashedCustomerCounts.merge(digest, 1, Integer::sum);
      }
    }

    int n = allAmounts.size();
    if (n == 0) {
      return new MerchantFeatures(
          0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
          0, 0, 0, 0, 0, 0, 0, missingTimestampCount, missingSettledAtCount,
          invalidAmountCount, false, duplicateCount, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0);
    }

    Collections.sort(allAmounts);
    double medianTicket = percentile(allAmounts, 0.50);
    double p90Ticket = percentile(allAmounts, 0.90);
    double avgTicket = allAmounts.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);

    long spanDaysRaw = (minTime != null && maxTime != null)
        ? Math.max(1L, Duration.between(minTime, maxTime).toDays() + 1L)
        : 1L;
    int observedDays = (int) spanDaysRaw;
    // Never extrapolate tiny <7-day windows artificially up by 3x; only normalize windows >= 7 days
    double monthScale = observedDays >= 7 ? (30.0 / observedDays) : 1.0;
    double monthlyDigitalVolume = totalSuccessVol * monthScale;

    double upiCountShare = (double) upiCount / n;
    double upiValueShare = totalSuccessVol > 0.0 ? (upiVol / totalSuccessVol) : upiCountShare;
    double cardOtherShare = (double) cardOtherCount / n;
    double highTicketShare = (double) highTicketCount / n;
    double failedShare = (double) failedCount / n;
    double cancelledAbandonedShare = (double) cancelledAbandonedCount / n;
    boolean settlementDataObserved = settledDelaySamples > 0;
    double avgSettlementDelayHours = settlementDataObserved
        ? (settlementDelayHoursSum / settledDelaySamples)
        : 24.0;

    double recentGrowthRate = computeDailyRateGrowth(validTimedTx, minTime, maxTime, fallbackTime);

    int repeatTxCount = hashedCustomerCounts.values().stream()
        .filter(c -> c > 1)
        .mapToInt(Integer::intValue)
        .sum();
    double repeatCustomerFrequency = (double) repeatTxCount / n;
    double highTicketFailureRate = highTicketCount > 0
        ? ((double) highTicketFailed / highTicketCount)
        : 0.0;
    int lowTicketCount = Math.max(0, n - highTicketCount);
    int lowTicketFailed = Math.max(0, (failedCount + cancelledAbandonedCount) - highTicketFailed);
    double lowTicketFailureRate = lowTicketCount > 0
        ? ((double) lowTicketFailed / lowTicketCount)
        : 0.0;

    SelfHistoryMetrics history = computeSelfHistoryMetrics(validTimedTx, minTime, maxTime, fallbackTime);

    return new MerchantFeatures(
        totalSuccessVol,
        monthlyDigitalVolume,
        upiVol,
        upiCountShare,
        upiValueShare,
        cardOtherShare,
        avgTicket,
        medianTicket,
        highTicketCount,
        highTicketShare,
        failedShare,
        cancelledAbandonedShare,
        recentGrowthRate,
        avgSettlementDelayHours,
        pendingSettlementInr,
        repeatCustomerFrequency,
        n,
        observedDays,
        highTicketFailed,
        highTicketFailureRate,
        p90Ticket,
        pendingSettlementCount,
        nonUpiVol,
        missingTimestampCount,
        missingSettledAtCount,
        invalidAmountCount,
        settlementDataObserved,
        duplicateCount,
        history.recentCount(),
        history.priorCount(),
        history.recentSuccessRate(),
        history.priorSuccessRate(),
        history.recentAvgTicket(),
        history.priorAvgTicket(),
        lowTicketFailureRate
    );
  }

  private record SelfHistoryMetrics(
      int priorCount,
      int recentCount,
      double priorSuccessRate,
      double recentSuccessRate,
      double priorAvgTicket,
      double recentAvgTicket
  ) {
  }

  private SelfHistoryMetrics computeSelfHistoryMetrics(
      List<Transaction> transactions,
      LocalDateTime minTime,
      LocalDateTime maxTime,
      LocalDateTime fallbackTime) {
    if (minTime == null || maxTime == null || transactions.size() < 4) {
      return new SelfHistoryMetrics(0, transactions.size(), 0.0, 0.0, 0.0, 0.0);
    }
    long totalHours = Math.max(1L, Duration.between(minTime, maxTime).toHours());
    if (totalHours < 24L) {
      return new SelfHistoryMetrics(0, transactions.size(), 0.0, 0.0, 0.0, 0.0);
    }
    LocalDateTime midpoint = minTime.plusHours(totalHours / 2);
    int priorCount = 0, priorSuccess = 0, recentCount = 0, recentSuccess = 0;
    double priorSum = 0.0, recentSum = 0.0;
    for (Transaction tx : transactions) {
      LocalDateTime t = tx.getTransactionTime() != null ? tx.getTransactionTime() : fallbackTime;
      double amt = parsePositiveFiniteAmount(tx.getAmount());
      boolean ok = "SUCCESS".equalsIgnoreCase(tx.getStatus());
      if (t.isBefore(midpoint)) {
        priorCount++;
        priorSum += amt;
        if (ok) priorSuccess++;
      } else {
        recentCount++;
        recentSum += amt;
        if (ok) recentSuccess++;
      }
    }
    return new SelfHistoryMetrics(
        priorCount,
        recentCount,
        priorCount > 0 ? (double) priorSuccess / priorCount : 0.0,
        recentCount > 0 ? (double) recentSuccess / recentCount : 0.0,
        priorCount > 0 ? priorSum / priorCount : 0.0,
        recentCount > 0 ? recentSum / recentCount : 0.0
    );
  }

  private double computeDailyRateGrowth(
      List<Transaction> transactions,
      LocalDateTime minTime,
      LocalDateTime maxTime,
      LocalDateTime fallbackTime) {
    if (minTime == null || maxTime == null || transactions.size() < 4) {
      return 0.0;
    }
    long totalHours = Math.max(1L, Duration.between(minTime, maxTime).toHours());
    if (totalHours < 48L) {
      return 0.0;
    }
    LocalDateTime midpoint = minTime.plusHours(totalHours / 2);
    double earlierVol = 0.0;
    double recentVol = 0.0;
    for (Transaction tx : transactions) {
      if (!"SUCCESS".equalsIgnoreCase(tx.getStatus())) {
        continue;
      }
      LocalDateTime t = tx.getTransactionTime() != null ? tx.getTransactionTime() : fallbackTime;
      double amt = parsePositiveFiniteAmount(tx.getAmount());
      if (t.isBefore(midpoint)) {
        earlierVol += amt;
      } else {
        recentVol += amt;
      }
    }
    double earlierDays = Math.max(1.0, (totalHours / 2.0) / 24.0);
    double recentDays = Math.max(1.0, (totalHours - totalHours / 2.0) / 24.0);
    double earlierDaily = earlierVol / earlierDays;
    double recentDaily = recentVol / recentDays;
    if (earlierDaily <= 0.0) {
      return recentDaily > 0.0 ? 0.25 : 0.0;
    }
    double delta = (recentDaily - earlierDaily) / earlierDaily;
    return Math.max(-0.95, Math.min(2.0, delta));
  }

  private boolean isCancelledOrAbandoned(String reason) {
    return reason.contains("CANCEL")
        || reason.contains("ABANDON")
        || reason.contains("EXPIRED")
        || reason.contains("DROP")
        || reason.contains("CUSTOMER_TIMEOUT");
  }

  private double percentile(List<Double> sorted, double q) {
    if (sorted.isEmpty()) {
      return 0.0;
    }
    int idx = (int) Math.min(sorted.size() - 1, Math.max(0, Math.round(q * (sorted.size() - 1))));
    return sorted.get(idx);
  }

  private double parsePositiveFiniteAmount(BigDecimal value) {
    if (value == null) {
      return -1.0;
    }
    double d = value.doubleValue();
    return (Double.isFinite(d) && d > 0.0) ? d : -1.0;
  }

  private String safeUpper(String value) {
    return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
  }

  private String saltedHash(byte[] salt, String input) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      md.update(salt);
      byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder(16);
      for (int i = 0; i < 8; i++) {
        sb.append(String.format("%02x", digest[i]));
      }
      return sb.toString();
    } catch (Exception ex) {
      return Integer.toHexString(input.hashCode());
    }
  }
}
