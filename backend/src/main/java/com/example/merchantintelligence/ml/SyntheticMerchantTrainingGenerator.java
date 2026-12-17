package com.example.merchantintelligence.ml;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Generates clearly labeled synthetic anonymized merchant telemetry profiles
 * for reproducible offline model training and held-out validation.
 */
public final class SyntheticMerchantTrainingGenerator {

  public static final long TRAINING_SEED = 20260417L;
  public static final String DATASET_ORIGIN = "SYNTHETIC_GENERATOR_V1";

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

    // 1. HIGH_TICKET_RETENTION: large ticket sizes, high failure/cancel drag, slowing digital growth
    for (int i = 0; i < samplesPerClass; i++) {
      double avgTicket = clamp(3050 + rng.nextGaussian() * 1550, 1100, 9800);
      double medianTicket = clamp(avgTicket * (0.72 + rng.nextGaussian() * 0.12), 750, avgTicket * 1.05);
      double highTicketShare = clamp(0.42 + rng.nextGaussian() * 0.16, 0.12, 0.88);
      int txCount = (int) clamp(38 + rng.nextGaussian() * 16, 15, 110);
      double monthlyDigital = clamp(txCount * avgTicket * (0.78 + rng.nextGaussian() * 0.14), 70000, 420000);
      double totalVol = monthlyDigital * (0.85 + rng.nextDouble() * 0.35);
      double upiCountShare = clamp(0.56 + rng.nextGaussian() * 0.14, 0.22, 0.86);
      double upiValueShare = clamp(upiCountShare * (0.78 + rng.nextGaussian() * 0.10), 0.18, 0.80);
      double cardOtherShare = 1.0 - upiCountShare;
      double upiVol = totalVol * upiValueShare;
      double highTicketCount = Math.max(3, Math.round(txCount * highTicketShare));
      double failedShare = clamp(0.105 + rng.nextGaussian() * 0.042, 0.02, 0.26);
      double cancelledShare = clamp(0.062 + rng.nextGaussian() * 0.028, 0.01, 0.16);
      double growthRate = clamp(-0.13 + rng.nextGaussian() * 0.13, -0.45, 0.18);
      double settlementDelay = clamp(31.0 + rng.nextGaussian() * 11.5, 16.0, 68.0);
      double pendingSettlement = clamp(monthlyDigital * (0.12 + rng.nextDouble() * 0.14), 4000, 72000);
      double repeatFreq = clamp(0.26 + rng.nextGaussian() * 0.11, 0.05, 0.62);
      double target30d = clamp(
          monthlyDigital * (1.0 + growthRate * 0.45 - (failedShare + cancelledShare) * 0.65)
              + rng.nextGaussian() * 9500,
          45000, 450000);

      boolean anomalous = (failedShare + cancelledShare) >= 0.12 || growthRate <= -0.08;
      rows.add(new SyntheticRow(
          String.format("SYNTH_M_%04d", counter++),
          new double[] {
              totalVol, monthlyDigital, upiVol, upiCountShare, upiValueShare, cardOtherShare,
              avgTicket, medianTicket, highTicketCount, highTicketShare, failedShare,
              cancelledShare, growthRate, settlementDelay, pendingSettlement, repeatFreq
          },
          "HIGH_TICKET_RETENTION",
          anomalous,
          target30d
      ));
    }

    // 2. SETTLEMENT_RECONCILIATION_OPT: delayed payouts & unresolved settlement balances
    for (int i = 0; i < samplesPerClass; i++) {
      double avgTicket = clamp(1450 + rng.nextGaussian() * 680, 420, 3900);
      double medianTicket = clamp(avgTicket * (0.78 + rng.nextGaussian() * 0.10), 280, avgTicket);
      double highTicketShare = clamp(0.20 + rng.nextGaussian() * 0.10, 0.04, 0.52);
      int txCount = (int) clamp(75 + rng.nextGaussian() * 25, 28, 180);
      double monthlyDigital = clamp(txCount * avgTicket * (0.85 + rng.nextGaussian() * 0.14), 70000, 340000);
      double totalVol = monthlyDigital * (0.90 + rng.nextDouble() * 0.30);
      double upiCountShare = clamp(0.68 + rng.nextGaussian() * 0.11, 0.40, 0.90);
      double upiValueShare = clamp(upiCountShare * (0.88 + rng.nextGaussian() * 0.08), 0.32, 0.88);
      double cardOtherShare = 1.0 - upiCountShare;
      double upiVol = totalVol * upiValueShare;
      double highTicketCount = Math.round(txCount * highTicketShare);
      double failedShare = clamp(0.048 + rng.nextGaussian() * 0.020, 0.01, 0.11);
      double cancelledShare = clamp(0.028 + rng.nextGaussian() * 0.015, 0.005, 0.08);
      double growthRate = clamp(0.03 + rng.nextGaussian() * 0.10, -0.22, 0.28);
      double settlementDelay = clamp(54.0 + rng.nextGaussian() * 14.0, 32.0, 96.0);
      double pendingSettlement = clamp(monthlyDigital * (0.28 + rng.nextDouble() * 0.18), 18000, 125000);
      double repeatFreq = clamp(0.38 + rng.nextGaussian() * 0.12, 0.12, 0.72);
      double target30d = clamp(
          monthlyDigital * (1.0 + growthRate * 0.40 - (settlementDelay - 24.0) * 0.0012)
              + rng.nextGaussian() * 8500,
          45000, 380000);

      boolean anomalous = settlementDelay >= 42.0 || pendingSettlement >= 32000;
      rows.add(new SyntheticRow(
          String.format("SYNTH_M_%04d", counter++),
          new double[] {
              totalVol, monthlyDigital, upiVol, upiCountShare, upiValueShare, cardOtherShare,
              avgTicket, medianTicket, highTicketCount, highTicketShare, failedShare,
              cancelledShare, growthRate, settlementDelay, pendingSettlement, repeatFreq
          },
          "SETTLEMENT_RECONCILIATION_OPT",
          anomalous,
          target30d
      ));
    }

    // 3. UPI_GROWTH_ENGAGEMENT: moderate/high non-UPI share with opportunity to grow UPI acceptance
    for (int i = 0; i < samplesPerClass; i++) {
      double avgTicket = clamp(1280 + rng.nextGaussian() * 580, 320, 3200);
      double medianTicket = clamp(avgTicket * (0.80 + rng.nextGaussian() * 0.10), 220, avgTicket);
      double highTicketShare = clamp(0.19 + rng.nextGaussian() * 0.11, 0.03, 0.52);
      int txCount = (int) clamp(72 + rng.nextGaussian() * 26, 24, 175);
      double monthlyDigital = clamp(txCount * avgTicket * (0.86 + rng.nextGaussian() * 0.13), 50000, 290000);
      double totalVol = monthlyDigital * (0.88 + rng.nextDouble() * 0.30);
      double upiCountShare = clamp(0.47 + rng.nextGaussian() * 0.13, 0.18, 0.74);
      double upiValueShare = clamp(upiCountShare * (0.86 + rng.nextGaussian() * 0.09), 0.14, 0.70);
      double cardOtherShare = 1.0 - upiCountShare;
      double upiVol = totalVol * upiValueShare;
      double highTicketCount = Math.round(txCount * highTicketShare);
      double failedShare = clamp(0.054 + rng.nextGaussian() * 0.025, 0.01, 0.14);
      double cancelledShare = clamp(0.032 + rng.nextGaussian() * 0.018, 0.005, 0.10);
      double growthRate = clamp(0.08 + rng.nextGaussian() * 0.10, -0.15, 0.35);
      double settlementDelay = clamp(27.0 + rng.nextGaussian() * 8.5, 14.0, 48.0);
      double pendingSettlement = clamp(monthlyDigital * (0.05 + rng.nextDouble() * 0.08), 1000, 36000);
      double repeatFreq = clamp(0.32 + rng.nextGaussian() * 0.11, 0.08, 0.65);
      double target30d = clamp(
          monthlyDigital * (1.0 + growthRate * 0.55) + rng.nextGaussian() * 8000,
          45000, 340000);

      rows.add(new SyntheticRow(
          String.format("SYNTH_M_%04d", counter++),
          new double[] {
              totalVol, monthlyDigital, upiVol, upiCountShare, upiValueShare, cardOtherShare,
              avgTicket, medianTicket, highTicketCount, highTicketShare, failedShare,
              cancelledShare, growthRate, settlementDelay, pendingSettlement, repeatFreq
          },
          "UPI_GROWTH_ENGAGEMENT",
          false,
          target30d
      ));
    }

    // 4. STABLE_HEALTHY_ACCEPTANCE: high-frequency low/mid-ticket UPI (kirana / daily retail), low fail rate
    for (int i = 0; i < samplesPerClass; i++) {
      double avgTicket = clamp(310 + rng.nextGaussian() * 145, 75, 890);
      double medianTicket = clamp(avgTicket * (0.82 + rng.nextGaussian() * 0.08), 55, avgTicket);
      double highTicketShare = clamp(0.025 + rng.nextGaussian() * 0.022, 0.0, 0.11);
      int txCount = (int) clamp(240 + rng.nextGaussian() * 75, 80, 520);
      double monthlyDigital = clamp(txCount * avgTicket * (0.95 + rng.nextGaussian() * 0.10), 42000, 260000);
      double totalVol = monthlyDigital * (0.92 + rng.nextDouble() * 0.28);
      double upiCountShare = clamp(0.87 + rng.nextGaussian() * 0.055, 0.72, 0.98);
      double upiValueShare = clamp(upiCountShare * (0.96 + rng.nextGaussian() * 0.03), 0.68, 0.98);
      double cardOtherShare = 1.0 - upiCountShare;
      double upiVol = totalVol * upiValueShare;
      double highTicketCount = Math.round(txCount * highTicketShare);
      double failedShare = clamp(0.018 + rng.nextGaussian() * 0.011, 0.002, 0.048);
      double cancelledShare = clamp(0.012 + rng.nextGaussian() * 0.008, 0.001, 0.038);
      double growthRate = clamp(0.08 + rng.nextGaussian() * 0.07, -0.05, 0.28);
      double settlementDelay = clamp(21.0 + rng.nextGaussian() * 4.5, 10.0, 32.0);
      double pendingSettlement = clamp(monthlyDigital * (0.025 + rng.nextDouble() * 0.035), 400, 12000);
      double repeatFreq = clamp(0.58 + rng.nextGaussian() * 0.12, 0.28, 0.88);
      double target30d = clamp(
          monthlyDigital * (1.0 + growthRate * 0.50) + rng.nextGaussian() * 6500,
          35000, 320000);

      rows.add(new SyntheticRow(
          String.format("SYNTH_M_%04d", counter++),
          new double[] {
              totalVol, monthlyDigital, upiVol, upiCountShare, upiValueShare, cardOtherShare,
              avgTicket, medianTicket, highTicketCount, highTicketShare, failedShare,
              cancelledShare, growthRate, settlementDelay, pendingSettlement, repeatFreq
          },
          "STABLE_HEALTHY_ACCEPTANCE",
          false,
          target30d
      ));
    }

    return rows;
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
