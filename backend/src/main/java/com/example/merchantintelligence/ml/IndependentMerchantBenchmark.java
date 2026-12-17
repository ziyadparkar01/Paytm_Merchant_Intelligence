package com.example.merchantintelligence.ml;

import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * Independent 10-profile synthetic merchant evaluation harness.
 * Evaluates in-support behavioral anomaly detection, OOD / support gating,
 * calibrated opportunity classification, and conformal trend intervals separately
 * so OOD profiles are never conflated with behavioral false positives.
 */
public final class IndependentMerchantBenchmark {

  public record BenchmarkCaseResult(
      String profileName,
      int histTxCount,
      double histMonthlyInr,
      double actualNext30dInr,
      MlPrediction prediction,
      boolean expectedOutOfDistribution,
      boolean groundTruthAnomalous,
      String expectedCategoryHint,
      double forecastAbsPctError,
      boolean coveredBy80Interval
  ) {
  }

  public record BenchmarkSummary(
      List<BenchmarkCaseResult> cases,
      int inSupportCount,
      double inSupportAnomalyAccuracy,
      double inSupportNormalFpr,
      int oodCount,
      double oodDetectionRate,
      double meanAbsPctError,
      double interval80Coverage
  ) {
  }

  private static final LocalDateTime ANCHOR = LocalDateTime.of(2026, 12, 17, 18, 0);

  private IndependentMerchantBenchmark() {
  }

  public static void main(String[] args) {
    String path = args != null && args.length > 0
        ? args[0]
        : "classpath:ml/merchant-copilot-models-v2.1.0.bin";
    TribuoMlModelRegistry registry = new TribuoMlModelRegistry(new DefaultResourceLoader(), path);
    registry.reload();
    BenchmarkSummary summary = run(registry);

    System.out.println("=== Independent 10-Profile Synthetic Merchant Benchmark (Days 1-30 -> Days 31-60) ===");
    for (BenchmarkCaseResult c : summary.cases()) {
      MlPrediction p = c.prediction();
      System.out.printf(Locale.ROOT,
          "%-18s | tx=%3d | ood=%-5s (exp=%-5s) | rel=%-19s | seg=%-26s | opp=%-28s | conf=%.2f | anom=%-5s (gt=%-5s) | pred30d=INR %7.0f [%7.0f..%7.0f] actual=%7.0f | APE=%4.1f%% | cov=%s%n",
          c.profileName(), c.histTxCount(), p.outOfDistribution(), c.expectedOutOfDistribution(),
          p.reliabilityStatus(), p.merchantSegment(), p.opportunityType(),
          p.opportunityConfidence(), p.anomalous(), c.groundTruthAnomalous(),
          p.projected30dVolumeInr(), p.forecastLowerInr(), p.forecastUpperInr(),
          c.actualNext30dInr(), c.forecastAbsPctError(), c.coveredBy80Interval());
    }
    System.out.printf(Locale.ROOT,
        "In-Support (%d cases): Behavioral Anomaly Acc=%.1f%% | Normal FPR=%.1f%% | Mean APE=%.1f%% | Empirical Coverage=%.1f%%%n",
        summary.inSupportCount(),
        summary.inSupportAnomalyAccuracy() * 100.0,
        summary.inSupportNormalFpr() * 100.0,
        summary.meanAbsPctError(),
        summary.interval80Coverage() * 100.0);
    System.out.printf(Locale.ROOT,
        "OOD / Support Gate (%d cases): OOD Detection Rate=%.1f%%%n",
        summary.oodCount(),
        summary.oodDetectionRate() * 100.0);
  }

  public static BenchmarkSummary run(MlModelRegistry registry) {
    MerchantFeatureExtractor extractor = new MerchantFeatureExtractor();
    Random rng = new Random(99887766L);

    List<BenchmarkCaseResult> results = new ArrayList<>();
    results.add(evalProfile("SMALL_GROCERY", 4.5, 210, 0.90, 0.015, 0.010, 19.0, 0.02, 0.05, false, false, "STABLE_HEALTHY_ACCEPTANCE", 30, rng, extractor, registry));
    results.add(evalProfile("ELECTRONICS", 1.8, 4200, 0.65, 0.110, 0.065, 28.0, 0.08, -0.15, false, true, "HIGH_TICKET_RETENTION", 30, rng, extractor, registry));
    results.add(evalProfile("RESTAURANT", 3.6, 780, 0.54, 0.032, 0.022, 23.0, 0.03, 0.06, false, false, "UPI_GROWTH_ENGAGEMENT", 30, rng, extractor, registry));
    results.add(evalProfile("CLOTHING", 2.4, 1550, 0.44, 0.040, 0.025, 25.0, 0.05, 0.08, false, false, "UPI_GROWTH_ENGAGEMENT", 30, rng, extractor, registry));
    results.add(evalProfile("HIGH_TICKET", 1.6, 4800, 0.72, 0.135, 0.075, 26.0, 0.09, -0.22, false, true, "HIGH_TICKET_RETENTION", 30, rng, extractor, registry));
    results.add(evalProfile("LOW_VOLUME", 0.30, 820, 0.75, 0.040, 0.020, 24.0, 0.03, 0.00, true, false, "UNSUPPORTED_PROFILE", 30, rng, extractor, registry));
    results.add(evalProfile("SETTLEMENT_DELAY", 2.9, 1380, 0.66, 0.042, 0.024, 66.0, 0.34, -0.03, false, true, "SETTLEMENT_RECONCILIATION_OPT", 30, rng, extractor, registry));
    results.add(evalProfile("HIGH_FAILURES", 2.2, 2100, 0.68, 0.180, 0.090, 27.0, 0.06, -0.18, false, true, "HIGH_TICKET_RETENTION", 30, rng, extractor, registry));
    results.add(evalProfile("STABLE_MERCHANT", 6.5, 290, 0.89, 0.012, 0.008, 20.0, 0.02, 0.04, false, false, "STABLE_HEALTHY_ACCEPTANCE", 30, rng, extractor, registry));
    results.add(evalProfile("UNUSUAL_BEHAVIOR", 0.6, 85000, 0.12, 0.250, 0.220, 120.0, 0.55, -0.45, true, true, "UNSUPPORTED_PROFILE", 30, rng, extractor, registry));

    int inSupport = 0;
    int anomCorrect = 0;
    int inSupportNormal = 0;
    int inSupportFp = 0;
    int oodCases = 0;
    int oodDetected = 0;
    double apeSum = 0.0;
    int covered = 0;

    for (BenchmarkCaseResult r : results) {
      if (r.expectedOutOfDistribution()) {
        oodCases++;
        if (r.prediction().outOfDistribution()) {
          oodDetected++;
        }
      } else {
        inSupport++;
        if (r.prediction().anomalous() == r.groundTruthAnomalous()) {
          anomCorrect++;
        }
        if (!r.groundTruthAnomalous()) {
          inSupportNormal++;
          if (r.prediction().anomalous()) {
            inSupportFp++;
          }
        }
        apeSum += r.forecastAbsPctError();
        if (r.coveredBy80Interval()) {
          covered++;
        }
      }
    }

    return new BenchmarkSummary(
        results,
        inSupport,
        inSupport > 0 ? (double) anomCorrect / inSupport : 0.0,
        inSupportNormal > 0 ? (double) inSupportFp / inSupportNormal : 0.0,
        oodCases,
        oodCases > 0 ? (double) oodDetected / oodCases : 0.0,
        inSupport > 0 ? apeSum / inSupport : 0.0,
        inSupport > 0 ? (double) covered / inSupport : 0.0
    );
  }

  private static BenchmarkCaseResult evalProfile(
      String name,
      double dailyTxRate,
      double meanTicket,
      double upiShare,
      double failProb,
      double cancelProb,
      double delayHours,
      double pendingShare,
      double drift,
      boolean expectedOod,
      boolean gtAnomalous,
      String expectedHint,
      int daysWindow,
      Random rng,
      MerchantFeatureExtractor extractor,
      MlModelRegistry registry) {

    List<Transaction> histTx = new ArrayList<>();
    double futureVol = 0.0;

    for (int d = 0; d < 60; d++) {
      boolean isFuture = d >= daysWindow;
      double mult = d < 15 ? 1.0 : (1.0 + drift);
      double lambda = Math.max(0.15, dailyTxRate * mult);
      int count = poisson(rng, lambda);
      for (int i = 0; i < count; i++) {
        LocalDateTime txTime = ANCHOR.minusDays(59 - d).withHour(10 + rng.nextInt(11)).withMinute(rng.nextInt(60));
        double amtVal = Math.max(30.0, Math.round(meanTicket * Math.exp(rng.nextGaussian() * 0.42 - 0.09) * 100.0) / 100.0);
        BigDecimal amt = BigDecimal.valueOf(amtVal).setScale(2, RoundingMode.HALF_UP);
        boolean isUpi = rng.nextDouble() < upiShare;
        String method = isUpi ? "UPI" : "CARD";
        String channel = isUpi ? "PAYTM_UPI_QR" : "CREDIT_CARD";
        double u = rng.nextDouble();
        String status = "SUCCESS";
        String failReason = null;
        if (u < failProb) {
          status = "FAILED";
          failReason = "ISSUER_DECLINED";
        } else if (u < failProb + cancelProb) {
          status = "FAILED";
          failReason = "CUSTOMER_CANCELLED";
        }

        if (!isFuture) {
          String settleStatus = "NOT_APPLICABLE";
          LocalDateTime settledAt = null;
          if ("SUCCESS".equals(status)) {
            if (d >= 27 && rng.nextDouble() < Math.min(0.90, pendingShare * 2.2) || rng.nextDouble() < pendingShare * 0.5) {
              settleStatus = "PENDING_SETTLEMENT";
            } else {
              settleStatus = "SETTLED";
              settledAt = txTime.plusHours(Math.max(4L, Math.round(delayHours + rng.nextGaussian() * 4.0)));
            }
          }
          histTx.add(new Transaction(
              name, name + "-" + d + "-" + i, "BenchBuyer-" + rng.nextInt(40),
              method, channel, amt, BigDecimal.ZERO, "SETTLED".equals(settleStatus) ? amt : BigDecimal.ZERO,
              status, failReason, settleStatus, settledAt != null ? "B-" + d : null, txTime, settledAt));
        } else if ("SUCCESS".equals(status)) {
          futureVol += amtVal;
        }
      }
    }

    MerchantFeatures features = extractor.extract(histTx);
    MlPrediction pred = registry.predict(features);
    double ape = futureVol > 0.0
        ? (Math.abs(pred.projected30dVolumeInr() - futureVol) / futureVol) * 100.0
        : 0.0;
    boolean covered = futureVol >= pred.forecastLowerInr() && futureVol <= pred.forecastUpperInr();

    return new BenchmarkCaseResult(
        name, features.transactionCount(), features.monthlyDigitalVolumeInr(), futureVol,
        pred, expectedOod, gtAnomalous, expectedHint, Math.round(ape * 10.0) / 10.0, covered);
  }

  private static int poisson(Random rng, double lambda) {
    double L = Math.exp(-Math.min(lambda, 25.0));
    int k = 0;
    double p = 1.0;
    do {
      k++;
      p *= rng.nextDouble();
    } while (p > L);
    return k - 1;
  }
}
