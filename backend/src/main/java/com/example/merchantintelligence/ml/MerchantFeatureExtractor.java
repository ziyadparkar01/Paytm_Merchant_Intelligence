package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Extracts anonymized 16-feature numerical vectors from merchant transactions.
 * Zero raw customer names, phone numbers, emails, or UPI VPAs are preserved in outputs.
 */
@Component
public class MerchantFeatureExtractor {

  private static final double HIGH_TICKET_THRESHOLD = 2000.0;

  public MerchantFeatures extract(List<Transaction> transactions) {
    if (transactions == null || transactions.isEmpty()) {
      return new MerchantFeatures(
          0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
          0, 0, 0, 0, 0, 0, 0);
    }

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

    double settlementDelayHoursSum = 0.0;
    int settledDelaySamples = 0;

    LocalDateTime minTime = null;
    LocalDateTime maxTime = null;

    byte[] salt = new byte[16];
    new SecureRandom().nextBytes(salt);
    Map<String, Integer> hashedCustomerCounts = new HashMap<>();

    for (Transaction tx : transactions) {
      double amount = safeAmount(tx.getAmount());
      allAmounts.add(amount);

      LocalDateTime txTime = tx.getTransactionTime() != null ? tx.getTransactionTime() : LocalDateTime.now();
      if (minTime == null || txTime.isBefore(minTime)) {
        minTime = txTime;
      }
      if (maxTime == null || txTime.isAfter(maxTime)) {
        maxTime = txTime;
      }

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
          long hours = Math.max(1L, Duration.between(txTime, tx.getSettledAt()).toHours());
          settlementDelayHoursSum += hours;
          settledDelaySamples++;
        } else if ("PENDING_SETTLEMENT".equals(settlementStatus)) {
          settlementDelayHoursSum += 48.0;
          settledDelaySamples++;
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

    int n = transactions.size();
    Collections.sort(allAmounts);
    double medianTicket = percentile(allAmounts, 0.50);
    double p90Ticket = percentile(allAmounts, 0.90);
    double avgTicket = allAmounts.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);

    long spanDaysRaw = (minTime != null && maxTime != null)
        ? Math.max(1L, Duration.between(minTime, maxTime).toDays() + 1L)
        : 30L;
    int observedDays = (int) spanDaysRaw;
    double monthScale = observedDays >= 20 ? (30.0 / observedDays) : Math.min(30.0 / observedDays, 3.0);
    double monthlyDigitalVolume = totalSuccessVol * monthScale;

    double upiCountShare = (double) upiCount / n;
    double upiValueShare = totalSuccessVol > 0.0 ? (upiVol / totalSuccessVol) : upiCountShare;
    double cardOtherShare = (double) cardOtherCount / n;
    double highTicketShare = (double) highTicketCount / n;
    double failedShare = (double) failedCount / n;
    double cancelledAbandonedShare = (double) cancelledAbandonedCount / n;
    double avgSettlementDelayHours = settledDelaySamples > 0
        ? (settlementDelayHoursSum / settledDelaySamples)
        : 24.0;

    double recentGrowthRate = computePeriodGrowthRate(transactions, minTime, maxTime);

    int repeatTxCount = hashedCustomerCounts.values().stream()
        .filter(c -> c > 1)
        .mapToInt(Integer::intValue)
        .sum();
    double repeatCustomerFrequency = (double) repeatTxCount / n;
    double highTicketFailureRate = highTicketCount > 0
        ? ((double) highTicketFailed / highTicketCount)
        : 0.0;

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
        nonUpiVol
    );
  }

  private double computePeriodGrowthRate(
      List<Transaction> transactions,
      LocalDateTime minTime,
      LocalDateTime maxTime) {
    if (minTime == null || maxTime == null || transactions.size() < 4) {
      return 0.0;
    }
    long totalHours = Math.max(24L, Duration.between(minTime, maxTime).toHours());
    LocalDateTime midpoint = minTime.plusHours(totalHours / 2);
    double earlierVol = 0.0;
    double recentVol = 0.0;
    for (Transaction tx : transactions) {
      if (!"SUCCESS".equalsIgnoreCase(tx.getStatus())) {
        continue;
      }
      LocalDateTime t = tx.getTransactionTime() != null ? tx.getTransactionTime() : midpoint;
      double amt = safeAmount(tx.getAmount());
      if (t.isBefore(midpoint)) {
        earlierVol += amt;
      } else {
        recentVol += amt;
      }
    }
    if (earlierVol <= 0.0) {
      return recentVol > 0.0 ? 0.25 : 0.0;
    }
    double delta = (recentVol - earlierVol) / earlierVol;
    return Math.max(-0.95, Math.min(2.0, delta));
  }

  private boolean isCancelledOrAbandoned(String reason) {
    return reason.contains("CANCEL")
        || reason.contains("TIMEOUT")
        || reason.contains("ABANDON")
        || reason.contains("EXPIRED")
        || reason.contains("DROP");
  }

  private double percentile(List<Double> sorted, double q) {
    if (sorted.isEmpty()) {
      return 0.0;
    }
    int idx = (int) Math.min(sorted.size() - 1, Math.max(0, Math.round(q * (sorted.size() - 1))));
    return sorted.get(idx);
  }

  private double safeAmount(BigDecimal value) {
    return value == null ? 0.0 : value.doubleValue();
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
