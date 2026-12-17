package com.example.merchantintelligence.ml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.service.CsvImportService;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

class MlPipelineAndInferenceTest {

  private final MerchantFeatureExtractor extractor = new MerchantFeatureExtractor();

  @Test
  void extracts16PiiFreeNumericalFeaturesCorrectly() {
    LocalDateTime now = LocalDateTime.of(2026, 12, 17, 18, 0);
    List<Transaction> txs = List.of(
        new Transaction("M1", "R1", "Buyer-Alpha", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("4500.00"), BigDecimal.ZERO, new BigDecimal("4500.00"),
            "SUCCESS", null, "SETTLED", "B1", now.minusDays(10), now.minusDays(9)),
        new Transaction("M1", "R2", "Buyer-Alpha", "UPI", "PAYTM_SOUNDBOX_UPI",
            new BigDecimal("3500.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "UPI_LIMIT_EXCEEDED", "NOT_APPLICABLE", null, now.minusDays(6), null),
        new Transaction("M1", "R3", "Buyer-Beta", "CARD", "CREDIT_CARD",
            new BigDecimal("1200.00"), new BigDecimal("22.20"), new BigDecimal("1177.80"),
            "SUCCESS", null, "PENDING_SETTLEMENT", null, now.minusDays(1), null),
        new Transaction("M1", "R4", "Buyer-Gamma", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("2800.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, now, null)
    );

    MerchantFeatures f = extractor.extract(txs);

    assertThat(f.toVector()).hasSize(16);
    assertThat(f.asFeatureMap()).containsKeys(MerchantFeatures.FEATURE_NAMES.toArray(String[]::new));
    assertThat(f.totalVolumeInr()).isEqualTo(5700.0);
    assertThat(f.upiVolumeInr()).isEqualTo(4500.0);
    assertThat(f.upiCountShare()).isEqualTo(0.75);
    assertThat(f.cardOtherShare()).isEqualTo(0.25);
    assertThat(f.highTicketOver2kCount()).isEqualTo(3.0);
    assertThat(f.failedShare()).isEqualTo(0.25);
    assertThat(f.cancelledAbandonedShare()).isEqualTo(0.25);
    assertThat(f.pendingSettlementInr()).isEqualTo(1200.0);
    assertThat(f.repeatCustomerFrequency()).isEqualTo(0.5); // Buyer-Alpha appears twice out of 4
    // Assert zero raw customer names appear in feature map keys
    assertThat(f.asFeatureMap().keySet().toString())
        .doesNotContain("Buyer-Alpha")
        .doesNotContain("Buyer-Beta");
  }

  @Test
  void trainsEvaluatesAndSerializesBundleWithHonestSyntheticSplitMetrics(@TempDir Path tmpDir) throws Exception {
    Path csv = tmpDir.resolve("synthetic_train.csv");
    Path bundle = tmpDir.resolve("bundle.bin");
    Path manifestJson = tmpDir.resolve("manifest.json");

    List<SyntheticMerchantTrainingGenerator.SyntheticRow> rows =
        SyntheticMerchantTrainingGenerator.generate(40);
    SyntheticMerchantTrainingGenerator.writeCsv(csv, rows);

    ModelManifest manifest = MerchantModelTrainer.trainAndSerialize(csv, bundle, manifestJson);

    assertThat(Files.exists(bundle)).isTrue();
    assertThat(Files.size(bundle)).isGreaterThan(1024L);
    assertThat(manifest.totalSyntheticSamples()).isEqualTo(160);
    assertThat(manifest.trainSampleCount()).isEqualTo(128);
    assertThat(manifest.testSampleCount()).isEqualTo(32);
    assertThat(manifest.datasetOrigin()).isEqualTo(SyntheticMerchantTrainingGenerator.DATASET_ORIGIN);
    assertThat(manifest.evaluation().classifierAccuracy()).isBetween(0.5, 1.0);
    assertThat(manifest.evaluation().anomalyF1()).isBetween(0.1, 1.0);
    assertThat(manifest.evaluation().trendRmseInr()).isGreaterThan(0.0);

    TribuoMlModelRegistry registry = new TribuoMlModelRegistry(
        new DefaultResourceLoader(), bundle.toUri().toString());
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
  void electronicsAndGrocerySyntheticDatasetsProduceMeaningfullyDifferentMlOutputs() throws Exception {
    Path repoDemoDir = Path.of("../demo-data").normalize();
    if (!Files.exists(repoDemoDir)) {
      repoDemoDir = Path.of("demo-data");
    }

    CsvImportService parser = new CsvImportService(null, null, null);
    List<Transaction> electronicsTxs;
    List<Transaction> kiranaTxs;
    try (InputStream elStream = Files.newInputStream(repoDemoDir.resolve("paytm_electronics_at_risk.csv"));
         InputStream krStream = Files.newInputStream(repoDemoDir.resolve("paytm_kirana_exempt.csv"))) {
      electronicsTxs = parser.parseCsvDetailed("SYNTH_EL", elStream).transactions();
      kiranaTxs = parser.parseCsvDetailed("SYNTH_KR", krStream).transactions();
    }

    TribuoMlModelRegistry registry = new TribuoMlModelRegistry(
        new DefaultResourceLoader(),
        "classpath:ml/merchant-copilot-models-v1.0.0.bin");
    registry.reload();

    MlPrediction elPred = registry.predict(extractor.extract(electronicsTxs));
    MlPrediction krPred = registry.predict(extractor.extract(kiranaTxs));

    assertThat(elPred.opportunityType()).isEqualTo("HIGH_TICKET_RETENTION");
    assertThat(krPred.opportunityType()).isEqualTo("STABLE_HEALTHY_ACCEPTANCE");
    assertThat(elPred.merchantSegment()).isNotEqualTo(krPred.merchantSegment());
    assertThat(elPred.anomalous()).isTrue();
    assertThat(elPred.projected30dVolumeInr()).isGreaterThan(krPred.projected30dVolumeInr());
  }
}
