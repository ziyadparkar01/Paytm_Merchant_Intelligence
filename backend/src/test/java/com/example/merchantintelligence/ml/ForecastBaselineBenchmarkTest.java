package com.example.merchantintelligence.ml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.example.merchantintelligence.ml.SyntheticMerchantTrainingGenerator.SyntheticRow;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class ForecastBaselineBenchmarkTest {
  @Test
  void replaysBundledSyntheticHoldoutAndChecksPairedErrors() throws Exception {
    var result = ForecastBaselineBenchmark.run(Path.of("src/main/resources/ml"));
    assertThat(result.seed()).isEqualTo(20260417L);
    assertThat(result.train()).isEqualTo(384);
    assertThat(result.calibration()).isEqualTo(128);
    assertThat(result.test()).isEqualTo(128);
    assertThat(result.model().maeInr()).isCloseTo(16377.30, within(0.005));
    assertThat(result.model().rmseInr()).isCloseTo(25313.81, within(0.005));
    assertThat(result.model().mapePct()).isCloseTo(23.19, within(0.005));
    assertThat(result.prior().maeInr()).isCloseTo(13347.07, within(0.005));
    assertThat(result.prior().rmseInr()).isCloseTo(18673.99, within(0.005));
    assertThat(result.prior().mapePct()).isCloseTo(21.12, within(0.005));
    assertThat(result.modelCloser()).isEqualTo(52);
    assertThat(result.priorCloser()).isEqualTo(76);
  }

  @Test
  void rejectsRepeatedMerchantAcrossLabelsBeforeSplitting() {
    var first = new SyntheticRow("same", new double[0], "A", false, 8000);
    var second = new SyntheticRow("same", new double[0], "B", false, 9000);
    assertThatThrownBy(() -> ForecastBaselineBenchmark.split(List.of(first, second), 1L))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Duplicate synthetic merchant");
  }
}
