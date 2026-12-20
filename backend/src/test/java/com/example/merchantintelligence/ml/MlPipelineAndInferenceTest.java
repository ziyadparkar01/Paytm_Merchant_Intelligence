package com.example.merchantintelligence.ml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.service.CsvImportService;
import com.example.merchantintelligence.service.DecisionThresholds;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

class MlPipelineAndInferenceTest {

  private final MerchantFeatureExtractor extractor = new MerchantFeatureExtractor();

  private TribuoMlModelRegistry loadV2Registry() {
    TribuoMlModelRegistry registry = new TribuoMlModelRegistry(
        new DefaultResourceLoader(),
        "classpath:ml/merchant-copilot-models-v2.1.0.bin");
    registry.reload();
    assertThat(registry.isReady()).isTrue();
    return registry;
  }

  @Test
  void extracts16PiiFreeNumericalFeaturesDeterministicallyAcrossMalformedInputs() {
    LocalDateTime anchor = LocalDateTime.of(2026, 12, 17, 18, 0);
    List<Transaction> txs = Arrays.asList(
        new Transaction("M1", "R1", "Buyer-Alpha", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("4500.00"), BigDecimal.ZERO, new BigDecimal("4500.00"),
            "SUCCESS", null, "SETTLED", "B1", anchor.minusDays(10), anchor.minusDays(9)),
        new Transaction("M1", "R2", "Buyer-Alpha", "UPI", "PAYTM_SOUNDBOX_UPI",
            new BigDecimal("3500.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "UPI_LIMIT_EXCEEDED", "NOT_APPLICABLE", null, anchor.minusDays(6), null),
        new Transaction("M1", "R3", "Buyer-Beta", "CARD", "CREDIT_CARD",
            new BigDecimal("1200.00"), new BigDecimal("22.20"), new BigDecimal("1177.80"),
            "SUCCESS", null, "PENDING_SETTLEMENT", null, null, null),
        new Transaction("M1", "R4", "Buyer-Gamma", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("2800.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, anchor, null),
        // Malformed inputs excluded safely
        null,
        new Transaction("M1", "R-BAD-AMT", "Buyer-Bad", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("-100.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "SUCCESS", null, "SETTLED", null, anchor.minusDays(2), null),
        new Transaction("M1", "R-NULL-AMT", "Buyer-Null", "UPI", "PAYTM_UPI_QR",
            null, BigDecimal.ZERO, BigDecimal.ZERO,
            "SUCCESS", null, "SETTLED", null, anchor.minusDays(2), null)
    );

    MerchantFeatures f1 = extractor.extract(txs);
    MerchantFeatures f2 = extractor.extract(txs);

    assertThat(f1.toVector()).containsExactly(f2.toVector());
    assertThat(f1.toVector()).hasSize(16);
    assertThat(f1.asFeatureMap()).containsKeys(MerchantFeatures.FEATURE_NAMES.toArray(String[]::new));
    assertThat(f1.transactionCount()).isEqualTo(4);
    assertThat(f1.invalidAmountCount()).isEqualTo(3);
    assertThat(f1.missingTimestampCount()).isEqualTo(1);
    assertThat(f1.totalVolumeInr()).isEqualTo(5700.0);
    assertThat(f1.upiVolumeInr()).isEqualTo(4500.0);
    assertThat(f1.upiCountShare()).isEqualTo(0.75);
    assertThat(f1.cardOtherShare()).isEqualTo(0.25);
    assertThat(f1.highTicketOver2kCount()).isEqualTo(3.0);
    assertThat(f1.failedShare()).isEqualTo(0.25);
    assertThat(f1.cancelledAbandonedShare()).isEqualTo(0.25);
    assertThat(f1.pendingSettlementInr()).isEqualTo(1200.0);
    assertThat(f1.repeatCustomerFrequency()).isEqualTo(0.5);
    assertThat(f1.asFeatureMap().keySet().toString())
        .doesNotContain("Buyer-Alpha")
        .doesNotContain("Buyer-Beta");
  }

  @Test
  void handlesEmptyMissingFeatureValuesAndNaNInfinitySafely() {
    TribuoMlModelRegistry registry = loadV2Registry();

    MerchantFeatures empty = extractor.extract(null);
    assertThat(empty.transactionCount()).isZero();
    MlPrediction insufficientPred = registry.predict(empty);
    assertThat(insufficientPred.reliabilityStatus()).isEqualTo(PredictionReliability.INSUFFICIENT_DATA);
    assertThat(insufficientPred.opportunityType()).isEqualTo("INSUFFICIENT_DATA");
    assertThat(insufficientPred.reliabilityReasons()).isNotEmpty();

    // Inject NaN and Infinity directly into MerchantFeatures to verify preprocessing safety
    MerchantFeatures nanFeatures = new MerchantFeatures(
        Double.NaN, Double.POSITIVE_INFINITY, 45000.0, 0.7, 0.7, 0.3,
        Double.NaN, 500.0, 5.0, 0.1, Double.NEGATIVE_INFINITY, 0.02,
        Double.NaN, 24.0, 3000.0, 0.5,
        25, 20, 1, 0.1, 1500.0, 2, 15000.0, 0, 0, 0, true);
    MlPrediction pred = registry.predict(nanFeatures);
    assertThat(pred.projected30dVolumeInr()).isFinite();
    assertThat(pred.opportunityConfidence()).isBetween(0.0, 1.0);
    assertThat(pred.anomalyScore()).isFinite();

    assertThatThrownBy(() -> registry.predict(null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void detectsInsufficientDataLowConfidenceAndUnsupportedExtremeProfiles() {
    TribuoMlModelRegistry registry = loadV2Registry();
    LocalDateTime now = LocalDateTime.of(2026, 12, 17, 18, 0);

    // 1. Insufficient (<5 transactions & 1 day span)
    List<Transaction> tiny = List.of(
        new Transaction("M-TINY", "T1", "B1", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("400.00"), BigDecimal.ZERO, new BigDecimal("400.00"),
            "SUCCESS", null, "SETTLED", "S1", now, now.plusHours(12)),
        new Transaction("M-TINY", "T2", "B2", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("600.00"), BigDecimal.ZERO, new BigDecimal("600.00"),
            "SUCCESS", null, "SETTLED", "S2", now, now.plusHours(12))
    );
    assertThat(registry.predict(extractor.extract(tiny)).reliabilityStatus())
        .isEqualTo(PredictionReliability.INSUFFICIENT_DATA);

    // 2. Short sparse ledger (6 txns across 3 days) -> LOW_CONFIDENCE or UNSUPPORTED_PROFILE, never VALID
    List<Transaction> sparse = List.of(
        new Transaction("M-SP", "S1", "B1", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("450.00"), BigDecimal.ZERO, new BigDecimal("450.00"),
            "SUCCESS", null, "SETTLED", "B1", now.minusDays(2), now.minusDays(1)),
        new Transaction("M-SP", "S2", "B2", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("520.00"), BigDecimal.ZERO, new BigDecimal("520.00"),
            "SUCCESS", null, "SETTLED", "B1", now.minusDays(2), now.minusDays(1)),
        new Transaction("M-SP", "S3", "B3", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("390.00"), BigDecimal.ZERO, new BigDecimal("390.00"),
            "SUCCESS", null, "SETTLED", "B2", now.minusDays(1), now),
        new Transaction("M-SP", "S4", "B4", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("610.00"), BigDecimal.ZERO, new BigDecimal("610.00"),
            "SUCCESS", null, "SETTLED", "B2", now.minusDays(1), now),
        new Transaction("M-SP", "S5", "B5", "CARD", "CREDIT_CARD",
            new BigDecimal("480.00"), BigDecimal.ZERO, new BigDecimal("480.00"),
            "SUCCESS", null, "SETTLED", "B3", now, now.plusHours(12)),
        new Transaction("M-SP", "S6", "B6", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("510.00"), BigDecimal.ZERO, new BigDecimal("510.00"),
            "SUCCESS", null, "SETTLED", "B3", now, now.plusHours(12))
    );
    MlPrediction sparsePred = registry.predict(extractor.extract(sparse));
    assertThat(sparsePred.reliabilityStatus())
        .isIn(PredictionReliability.LOW_CONFIDENCE, PredictionReliability.UNSUPPORTED_PROFILE);

    // 3. Extreme unseen outlier values (₹2,000,000/tx, 100% failure except one) -> UNSUPPORTED_PROFILE
    List<Transaction> extreme = List.of(
        new Transaction("M-EXT", "E1", "B1", "CARD", "CREDIT_CARD",
            new BigDecimal("2500000.00"), BigDecimal.ZERO, new BigDecimal("2500000.00"),
            "SUCCESS", null, "SETTLED", "B1", now.minusDays(20), now.minusDays(10)),
        new Transaction("M-EXT", "E2", "B2", "CARD", "CREDIT_CARD",
            new BigDecimal("3100000.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, now.minusDays(15), null),
        new Transaction("M-EXT", "E3", "B3", "CARD", "CREDIT_CARD",
            new BigDecimal("2800000.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, now.minusDays(10), null),
        new Transaction("M-EXT", "E4", "B4", "CARD", "CREDIT_CARD",
            new BigDecimal("2900000.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "BANK_TIMEOUT", "NOT_APPLICABLE", null, now.minusDays(5), null),
        new Transaction("M-EXT", "E5", "B5", "CARD", "CREDIT_CARD",
            new BigDecimal("3200000.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, now.minusDays(2), null)
    );
    MlPrediction extremePred = registry.predict(extractor.extract(extreme));
    assertThat(extremePred.reliabilityStatus()).isEqualTo(PredictionReliability.UNSUPPORTED_PROFILE);
    assertThat(extremePred.merchantSegment()).isEqualTo("OUT_OF_DISTRIBUTION");
  }

  @Test
  void trainsEvaluatesAndSerializesReproduciblyWithSameSeed(@TempDir Path tmpDir) throws Exception {
    Path csv = tmpDir.resolve("synthetic_train.csv");
    Path bundleA = tmpDir.resolve("bundleA.bin");
    Path manifestJsonA = tmpDir.resolve("manifestA.json");
    Path bundleB = tmpDir.resolve("bundleB.bin");
    Path manifestJsonB = tmpDir.resolve("manifestB.json");

    List<SyntheticMerchantTrainingGenerator.SyntheticRow> rows =
        SyntheticMerchantTrainingGenerator.generate(40);
    SyntheticMerchantTrainingGenerator.writeCsv(csv, rows);

    ModelManifest mA = MerchantModelTrainer.trainAndSerialize(csv, bundleA, manifestJsonA);
    ModelManifest mB = MerchantModelTrainer.trainAndSerialize(csv, bundleB, manifestJsonB);

    assertThat(Files.exists(bundleA)).isTrue();
    assertThat(Files.size(bundleA)).isGreaterThan(1024L);
    assertThat(mA.scaler().resolvedModelFeatureNames()).isEqualTo(FeatureScaler.MODEL_FEATURE_NAMES);
    assertThat(mA.trainSampleCount()).isEqualTo(96);
    assertThat(mA.trainingConfig().calibrationSampleCount()).isEqualTo(32);
    assertThat(mA.testSampleCount()).isEqualTo(32);
    assertThat(mA.datasetOrigin()).isEqualTo(SyntheticMerchantTrainingGenerator.DATASET_ORIGIN);

    // Exact reproducibility across runs on the same CSV and fixed seed
    assertThat(mA.evaluation().classifierAccuracy()).isEqualTo(mB.evaluation().classifierAccuracy());
    assertThat(mA.evaluation().anomalyF1()).isEqualTo(mB.evaluation().anomalyF1());
    assertThat(mA.evaluation().kmeansSilhouette()).isEqualTo(mB.evaluation().kmeansSilhouette());
    assertThat(mA.evaluation().trendRmseInr()).isEqualTo(mB.evaluation().trendRmseInr());
    assertThat(mA.trainingConfig()).isEqualTo(mB.trainingConfig());

    TribuoMlModelRegistry registry = new TribuoMlModelRegistry(
        new DefaultResourceLoader(), bundleA.toUri().toString());
    registry.reload();
    assertThat(registry.isReady()).isTrue();
    assertThat(registry.getStatus()).isEqualTo(MlModelRegistry.RegistryStatus.READY);
  }

  @Test
  void failsExplicitlyWithMissingOrCorruptModelFiles(@TempDir Path tmpDir) throws Exception {
    TribuoMlModelRegistry missing = new TribuoMlModelRegistry(
        new DefaultResourceLoader(),
        tmpDir.resolve("does-not-exist.bin").toUri().toString());
    missing.reload();

    assertThat(missing.isReady()).isFalse();
    assertThat(missing.getStatus()).isEqualTo(MlModelRegistry.RegistryStatus.MISSING);
    assertThatThrownBy(() -> missing.predict(extractor.extract(List.of())))
        .isInstanceOf(AiCoreUnavailableException.class)
        .hasMessageContaining("MISSING");

    Path corruptFile = tmpDir.resolve("corrupt.bin");
    Files.writeString(corruptFile, "NOT-A-VALID-TRIBUO-ZIP-BUNDLE", StandardCharsets.UTF_8);

    TribuoMlModelRegistry corrupt = new TribuoMlModelRegistry(
        new DefaultResourceLoader(), corruptFile.toUri().toString());
    corrupt.reload();

    assertThat(corrupt.isReady()).isFalse();
    assertThat(corrupt.getStatus()).isEqualTo(MlModelRegistry.RegistryStatus.CORRUPT);
    assertThatThrownBy(() -> corrupt.predict(extractor.extract(List.of())))
        .isInstanceOf(AiCoreUnavailableException.class)
        .hasMessageContaining("CORRUPT");
  }

  @Test
  void runsIndependent10ProfileSyntheticBenchmarkCleanly() {
    TribuoMlModelRegistry registry = loadV2Registry();
    IndependentMerchantBenchmark.BenchmarkSummary summary = IndependentMerchantBenchmark.run(registry);

    assertThat(summary.cases()).hasSize(10);
    assertThat(summary.cases())
        .filteredOn(c -> c.profileName().equals("SMALL_GROCERY") || c.profileName().equals("STABLE_MERCHANT"))
        .allSatisfy(c -> {
          assertThat(c.prediction().opportunityType()).isEqualTo("STABLE_HEALTHY_ACCEPTANCE");
          assertThat(c.prediction().anomalous()).isFalse();
        });

    assertThat(summary.cases())
        .filteredOn(c -> c.profileName().equals("ELECTRONICS") || c.profileName().equals("HIGH_TICKET"))
        .allSatisfy(c -> {
          assertThat(c.prediction().opportunityType()).isEqualTo("HIGH_TICKET_RETENTION");
          assertThat(c.prediction().anomalous()).isTrue();
        });

    assertThat(summary.cases())
        .filteredOn(c -> c.profileName().equals("SETTLEMENT_DELAY"))
        .singleElement()
        .satisfies(c -> assertThat(c.prediction().opportunityType()).isEqualTo("SETTLEMENT_RECONCILIATION_OPT"));

    assertThat(summary.cases())
        .filteredOn(c -> c.profileName().equals("UNUSUAL_BEHAVIOR") || c.profileName().equals("LOW_VOLUME"))
        .allSatisfy(c -> {
          assertThat(c.expectedOutOfDistribution()).isTrue();
          assertThat(c.prediction().outOfDistribution()).isTrue();
          assertThat(c.prediction().anomalous()).isFalse();
          assertThat(c.prediction().merchantSegment()).isEqualTo("OUT_OF_DISTRIBUTION");
          assertThat(c.prediction().reliabilityStatus()).isEqualTo(PredictionReliability.UNSUPPORTED_PROFILE);
        });
    assertThat(summary.oodDetectionRate()).isEqualTo(1.0);
    assertThat(summary.inSupportNormalFpr()).isLessThanOrEqualTo(0.25);
  }

  @Test
  void verifiesPhase11ValidationCorrectionsOnManifestAndConformalScaling() {
    TribuoMlModelRegistry registry = loadV2Registry();
    ModelManifest manifest = registry.getManifest().orElseThrow();

    assertThat(manifest.modelVersion()).isEqualTo("2.1.0");
    assertThat(manifest.scaler().resolvedClusterFeatureNames()).isEqualTo(FeatureScaler.CLUSTER_FEATURE_NAMES);
    assertThat(manifest.scaler().resolvedClusterFeatureNames()).hasSize(8);
    assertThat(manifest.clusterSegmentMap().values()).doesNotHaveDuplicates().hasSize(4);

    assertThat(manifest.evaluation().kmeansSeedStabilityAri()).isGreaterThanOrEqualTo(0.65);
    assertThat(manifest.evaluation().kmeansKStabilityAriSweep()).containsKeys("K=3", "K=4", "K=5", "K=6");
    assertThat(manifest.evaluation().anomalyF1()).isGreaterThanOrEqualTo(0.58);
    assertThat(manifest.evaluation().anomalyFalsePositiveRate()).isLessThanOrEqualTo(0.12);
    assertThat(manifest.evaluation().anomalyConfusionByClass())
        .containsKeys("HIGH_TICKET_RETENTION", "SETTLEMENT_RECONCILIATION_OPT");
    assertThat(manifest.evaluation().trendCoverageBySegment()).hasSize(4);

    double[] stableHighFreq = new double[] {
        90000, 90000, 82000, 0.90, 0.88, 0.10, 220, 180, 0, 0.0, 0.01, 0.01, 0.04, 18.0, 1200, 0.85
    };
    double[] volatileHighFailure = new double[] {
        110000, 110000, 45000, 0.35, 0.32, 0.65, 5500, 4800, 11, 0.55, 0.18, 0.08, -0.35, 68.0, 32000, 0.25
    };
    assertThat(MerchantModelTrainer.forecastDifficultyScale(volatileHighFailure))
        .isGreaterThan(MerchantModelTrainer.forecastDifficultyScale(stableHighFreq));
  }

  @Test
  void electronicsAndGrocerySyntheticDatasetsProduceMeaningfullyDifferentMlOutputs() throws Exception {
    Path repoDemoDir = Path.of("../demo-data").normalize();
    if (!Files.exists(repoDemoDir)) {
      repoDemoDir = Path.of("demo-data");
    }
    Path fixtureDir = Path.of("src/test/resources/fixtures");

    CsvImportService parser = new CsvImportService(null, null, null);
    List<Transaction> electronicsTxs;
    List<Transaction> kiranaTxs;
    try (InputStream elStream = Files.newInputStream(fixtureDir.resolve("paytm_electronics_at_risk.csv"));
         InputStream krStream = Files.newInputStream(repoDemoDir.resolve("paytm_kirana_exempt.csv"))) {
      electronicsTxs = parser.parseCsvDetailed("SYNTH_EL", elStream).transactions();
      kiranaTxs = parser.parseCsvDetailed("SYNTH_KR", krStream).transactions();
    }

    TribuoMlModelRegistry registry = loadV2Registry();

    MlPrediction elPred = registry.predict(extractor.extract(electronicsTxs));
    MlPrediction krPred = registry.predict(extractor.extract(kiranaTxs));

    assertThat(elPred.opportunityType()).isEqualTo("HIGH_TICKET_RETENTION");
    assertThat(krPred.opportunityType()).isEqualTo("STABLE_HEALTHY_ACCEPTANCE");
    assertThat(elPred.merchantSegment()).isNotEqualTo(krPred.merchantSegment());
    assertThat(elPred.anomalous()).isTrue();
    assertThat(elPred.projected30dVolumeInr()).isGreaterThan(krPred.projected30dVolumeInr());
  }

  @Test
  void decisionThresholdsMatchDocumentedDefaultsAndManifestTrainingConfig() {
    // Constants are pinned exactly to the documented Phase-2 values.
    assertThat(DecisionThresholds.MIN_TXNS_FOR_INFERENCE).isEqualTo(5);
    assertThat(DecisionThresholds.MIN_DAYS_FOR_INFERENCE).isEqualTo(2);
    assertThat(DecisionThresholds.MAX_VALID_Z_DEFAULT).isEqualTo(4.5);
    assertThat(DecisionThresholds.MIN_CONF_DEFAULT).isEqualTo(0.55);
    assertThat(DecisionThresholds.MIN_MARGIN_DEFAULT).isEqualTo(0.15);
    assertThat(DecisionThresholds.CLUSTER_P95_DEFAULT).isEqualTo(3.5388);
    assertThat(DecisionThresholds.CLUSTER_P99_DEFAULT).isEqualTo(4.4139);

    // Where the loaded v2.1.0 manifest exposes these thresholds, they agree with the constants.
    TribuoMlModelRegistry registry = loadV2Registry();
    ModelManifest.TrainingConfig cfg = registry.getManifest().orElseThrow().trainingConfig();
    assertThat(cfg).isNotNull();
    assertThat(cfg.maxValidOutlierZ()).isEqualTo(DecisionThresholds.MAX_VALID_Z_DEFAULT);
    assertThat(cfg.minValidConfidence()).isEqualTo(DecisionThresholds.MIN_CONF_DEFAULT);
    assertThat(cfg.minProbabilityMargin()).isEqualTo(DecisionThresholds.MIN_MARGIN_DEFAULT);
    assertThat(cfg.clusterDistanceP95()).isEqualTo(DecisionThresholds.CLUSTER_P95_DEFAULT);
    assertThat(cfg.clusterDistanceP99()).isEqualTo(DecisionThresholds.CLUSTER_P99_DEFAULT);
  }
}
