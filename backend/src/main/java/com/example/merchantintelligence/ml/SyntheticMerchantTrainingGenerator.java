package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.model.Transaction;
import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Simulates chronologically separated 60-day transaction histories for unique synthetic
 * merchants. Features are extracted strictly from Days 1..30 via MerchantFeatureExtractor
 * (ensuring identical training/inference preprocessing and zero future leakage), while
 * target 30-day digital volume is observed chronologically from Days 31..60.
 */
public final class SyntheticMerchantTrainingGenerator {

  public static final long TRAINING_SEED = 20260417L;
  public static final String DATASET_ORIGIN = "SYNTHETIC_CHRONO_LEDGER_V2";

  private static final MerchantFeatureExtractor EXTRACTOR = new MerchantFeatureExtractor();
  private static final LocalDateTime ANCHOR_DAY_60 = LocalDateTime.of(2026, 12, 17, 18, 0);

  public record SyntheticRow(
      String syntheticMerchantId,
      double[] features,
      String opportunityLabel,
      boolean anomalousProfile,
      double target30dVolumeInr
  ) {
  }

  private SyntheticMerchantTrainingGenerator() {
  }

  public static List<SyntheticRow> generate(int samplesPerClass) {
    Random rng = new Random(TRAINING_SEED);
    List<SyntheticRow> rows = new ArrayList<>(samplesPerClass * 4);
    int counter = 1;

    String[] classes = {
        "HIGH_TICKET_RETENTION",
        "SETTLEMENT_RECONCILIATION_OPT",
        "UPI_GROWTH_ENGAGEMENT",
        "STABLE_HEALTHY_ACCEPTANCE"
    };

    for (String archetype : classes) {
      for (int i = 0; i < samplesPerClass; i++) {
        String merchantId = String.format("SYNTH_M_%04d", counter++);
        rows.add(simulateChronologicalMerchant(merchantId, archetype, rng));
      }
    }
    return rows;
  }

  private static SyntheticRow simulateChronologicalMerchant(
      String merchantId,
      String archetype,
      Random rng) {

    // Base merchant structural parameters with realistic overlap across classes
    double baseDailyTx;
    double meanTicket;
    double ticketSigma;
    double upiShare;
    double baseFailProb;
    double baseCancelProb;
    double baseDelayHours;
    double pendingFraction;
    double drift30d;
    int customerPool;
    boolean behavioralAnomaly = false;

    switch (archetype) {
      case "HIGH_TICKET_RETENTION" -> {
        meanTicket = clamp(2400 + rng.nextGaussian() * 1100, 950, 7500);
        ticketSigma = 0.55;
        baseDailyTx = clamp(1.4 + rng.nextGaussian() * 0.65, 0.5, 4.5);
        upiShare = clamp(0.58 + rng.nextGaussian() * 0.14, 0.22, 0.88);
        baseFailProb = clamp(0.085 + rng.nextGaussian() * 0.032, 0.025, 0.22);
        baseCancelProb = clamp(0.055 + rng.nextGaussian() * 0.024, 0.01, 0.14);
        baseDelayHours = clamp(26.0 + rng.nextGaussian() * 7.5, 12.0, 48.0);
        pendingFraction = clamp(0.07 + rng.nextDouble() * 0.08, 0.01, 0.22);
        drift30d = clamp(-0.14 + rng.nextGaussian() * 0.11, -0.45, 0.15);
        customerPool = (int) clamp(26 + rng.nextGaussian() * 10, 10, 80);
        // Inject true high-ticket checkout anomaly in ~70% of HIGH_TICKET_RETENTION merchants
        if (rng.nextDouble() < 0.72) {
          behavioralAnomaly = true;
          baseFailProb = clamp(baseFailProb + 0.06, 0.08, 0.28);
          drift30d = clamp(drift30d - 0.08, -0.50, 0.05);
        }
      }
      case "SETTLEMENT_RECONCILIATION_OPT" -> {
        meanTicket = clamp(1200 + rng.nextGaussian() * 580, 320, 3500);
        ticketSigma = 0.45;
        baseDailyTx = clamp(2.8 + rng.nextGaussian() * 1.1, 0.8, 7.0);
        upiShare = clamp(0.68 + rng.nextGaussian() * 0.12, 0.32, 0.90);
        baseFailProb = clamp(0.042 + rng.nextGaussian() * 0.020, 0.01, 0.11);
        baseCancelProb = clamp(0.026 + rng.nextGaussian() * 0.014, 0.005, 0.08);
        baseDelayHours = clamp(50.0 + rng.nextGaussian() * 13.0, 26.0, 96.0);
        pendingFraction = clamp(0.24 + rng.nextDouble() * 0.16, 0.08, 0.55);
        drift30d = clamp(0.02 + rng.nextGaussian() * 0.10, -0.25, 0.26);
        customerPool = (int) clamp(45 + rng.nextGaussian() * 15, 16, 110);
        if (rng.nextDouble() < 0.72) {
          behavioralAnomaly = true;
          baseDelayHours = clamp(baseDelayHours + 14.0, 42.0, 110.0);
          pendingFraction = clamp(pendingFraction + 0.10, 0.20, 0.65);
        }
      }
      case "UPI_GROWTH_ENGAGEMENT" -> {
        meanTicket = clamp(1120 + rng.nextGaussian() * 480, 300, 2900);
        ticketSigma = 0.45;
        baseDailyTx = clamp(2.7 + rng.nextGaussian() * 1.0, 0.8, 6.5);
        upiShare = clamp(0.42 + rng.nextGaussian() * 0.11, 0.16, 0.68);
        baseFailProb = clamp(0.044 + rng.nextGaussian() * 0.020, 0.01, 0.11);
        baseCancelProb = clamp(0.025 + rng.nextGaussian() * 0.014, 0.005, 0.08);
        baseDelayHours = clamp(24.0 + rng.nextGaussian() * 5.5, 12.0, 40.0);
        pendingFraction = clamp(0.04 + rng.nextDouble() * 0.05, 0.01, 0.14);
        drift30d = clamp(0.08 + rng.nextGaussian() * 0.09, -0.15, 0.34);
        customerPool = (int) clamp(42 + rng.nextGaussian() * 14, 15, 100);
      }
      default -> { // STABLE_HEALTHY_ACCEPTANCE
        meanTicket = clamp(260 + rng.nextGaussian() * 130, 65, 850);
        ticketSigma = 0.40;
        baseDailyTx = clamp(7.2 + rng.nextGaussian() * 2.5, 2.0, 16.0);
        upiShare = clamp(0.88 + rng.nextGaussian() * 0.055, 0.70, 0.98);
        baseFailProb = clamp(0.015 + rng.nextGaussian() * 0.010, 0.002, 0.05);
        baseCancelProb = clamp(0.010 + rng.nextGaussian() * 0.007, 0.001, 0.04);
        baseDelayHours = clamp(20.0 + rng.nextGaussian() * 4.0, 10.0, 32.0);
        pendingFraction = clamp(0.02 + rng.nextDouble() * 0.03, 0.0, 0.08);
        drift30d = clamp(0.06 + rng.nextGaussian() * 0.07, -0.08, 0.25);
        customerPool = (int) clamp(110 + rng.nextGaussian() * 35, 30, 260);
      }
    }

    // Small boundary overlap & realistic stochastic operational noise (~5%)
    String finalLabel = archetype;
    if ("HIGH_TICKET_RETENTION".equals(archetype) && meanTicket < 1450 && baseFailProb < 0.06 && rng.nextDouble() < 0.45) {
      finalLabel = "UPI_GROWTH_ENGAGEMENT";
    } else if ("UPI_GROWTH_ENGAGEMENT".equals(archetype) && upiShare > 0.65 && meanTicket < 650) {
      finalLabel = "STABLE_HEALTHY_ACCEPTANCE";
    }

    List<Transaction> histWindow = new ArrayList<>();
    double futureSuccessVol = 0.0;

    //Simulate Days 0..29 (History) and Days 30..59 (Future chronological target window)
    double currentRegimeScale = 1.0;
    double futureShocks = clamp(1.0 + drift30d * 0.65 + rng.nextGaussian() * 0.14, 0.42, 1.75);

    for (int day = 0; day < 60; day++) {
      boolean isFuture = day >= 30;
      double weekFactor = day < 15 ? 1.0 : (isFuture ? futureShocks : (1.0 + drift30d));
      // Mild weekend bump
      double weekendBoost = (day % 7 >= 5) ? 1.12 : 0.96;
      double expectedCount = Math.max(0.2, baseDailyTx * currentRegimeScale * weekFactor * weekendBoost);
      int dailyCount = samplePoisson(rng, expectedCount);

      for (int j = 0; j < dailyCount; j++) {
        LocalDateTime txTime = ANCHOR_DAY_60.minusDays(59 - day)
            .withHour(9 + rng.nextInt(13))
            .withMinute(rng.nextInt(60));
        double logNormalAmt = meanTicket * Math.exp(rng.nextGaussian() * ticketSigma - 0.5 * ticketSigma * ticketSigma);
        double amtVal = Math.max(20.0, Math.round(logNormalAmt * 100.0) / 100.0);
        BigDecimal amount = BigDecimal.valueOf(amtVal).setScale(2, RoundingMode.HALF_UP);

        boolean isUpi = rng.nextDouble() < upiShare;
        String method = isUpi ? "UPI" : "CARD";
        String channel = isUpi ? "PAYTM_UPI_QR" : "CREDIT_CARD";

        // High-ticket fail hazard
        double failBoost = (amtVal > 2000.0 && "HIGH_TICKET_RETENTION".equals(archetype)) ? 0.04 : 0.0;
        double u = rng.nextDouble();
        String status;
        String failureReason = null;
        if (u < baseFailProb + failBoost) {
          status = "FAILED";
          failureReason = amtVal > 2000.0 ? "UPI_LIMIT_EXCEEDED" : "ISSUER_DECLINED";
        } else if (u < baseFailProb + failBoost + baseCancelProb) {
          status = "FAILED";
          failureReason = "CUSTOMER_CANCELLED";
        } else {
          status = "SUCCESS";
        }

        if (!isFuture) {
          String settleStatus = "NOT_APPLICABLE";
          LocalDateTime settledAt = null;
          if ("SUCCESS".equals(status)) {
            boolean pending = (day >= 28 && rng.nextDouble() < Math.min(0.85, pendingFraction * 2.0))
                || rng.nextDouble() < (pendingFraction * 0.45);
            if (pending) {
              settleStatus = "PENDING_SETTLEMENT";
            } else {
              settleStatus = "SETTLED";
              long delayH = Math.max(6L, Math.round(baseDelayHours + rng.nextGaussian() * 6.0));
              settledAt = txTime.plusHours(delayH);
            }
          }
          String buyerAlias = "SynthCust-" + rng.nextInt(Math.max(5, customerPool));
          histWindow.add(new Transaction(
              merchantId,
              merchantId + "-D" + day + "-" + j,
              buyerAlias,
              method,
              channel,
              amount,
              BigDecimal.ZERO,
              "SETTLED".equals(settleStatus) ? amount : BigDecimal.ZERO,
              status,
              failureReason,
              settleStatus,
              settledAt != null ? "SET-" + day : null,
              txTime,
              settledAt
          ));
        } else if ("SUCCESS".equals(status)) {
          futureSuccessVol += amtVal;
        }
      }
    }

    // Guarantee minimum 6 history rows so synthetic merchants reflect active businesses
    while (histWindow.size() < 6) {
      LocalDateTime txTime = ANCHOR_DAY_60.minusDays(35 + rng.nextInt(20));
      BigDecimal amt = BigDecimal.valueOf(Math.max(50.0, Math.round(meanTicket))).setScale(2, RoundingMode.HALF_UP);
      histWindow.add(new Transaction(
          merchantId, merchantId + "-PAD-" + histWindow.size(), "SynthCust-0",
          "UPI", "PAYTM_UPI_QR", amt, BigDecimal.ZERO, amt,
          "SUCCESS", null, "SETTLED", "SET-PAD", txTime, txTime.plusHours(Math.round(baseDelayHours))));
    }

    MerchantFeatures features = EXTRACTOR.extract(histWindow);
    double safeTarget = Math.max(5000.0, Math.round(futureSuccessVol * 100.0) / 100.0);

    return new SyntheticRow(
        merchantId,
        features.toVector(),
        finalLabel,
        behavioralAnomaly,
        safeTarget
    );
  }

  private static int samplePoisson(Random rng, double lambda) {
    double L = Math.exp(-Math.min(lambda, 30.0));
    int k = 0;
    double p = 1.0;
    do {
      k++;
      p *= rng.nextDouble();
    } while (p > L);
    return k - 1;
  }

  public static void writeCsv(Path outputPath, List<SyntheticRow> rows) throws IOException {
    if (outputPath.getParent() != null) {
      Files.createDirectories(outputPath.getParent());
    }
    try (BufferedWriter writer = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8)) {
      List<String> headers = new ArrayList<>();
      headers.add("dataset_origin");
      headers.add("synthetic_merchant_id");
      headers.addAll(MerchantFeatures.FEATURE_NAMES);
      headers.add("opportunity_label");
      headers.add("is_anomalous_profile");
      headers.add("projected_30d_volume_inr");
      writer.write(String.join(",", headers));
      writer.newLine();

      for (SyntheticRow row : rows) {
        List<String> cols = new ArrayList<>(headers.size());
        cols.add(DATASET_ORIGIN);
        cols.add(row.syntheticMerchantId());
        for (double val : row.features()) {
          cols.add(String.format(Locale.ROOT, "%.4f", val));
        }
        cols.add(row.opportunityLabel());
        cols.add(row.anomalousProfile() ? "1" : "0");
        cols.add(String.format(Locale.ROOT, "%.2f", row.target30dVolumeInr()));
        writer.write(String.join(",", cols));
        writer.newLine();
      }
    }
  }

  private static double clamp(double value, double min, double max) {
    return Math.max(min, Math.min(max, value));
  }
}
