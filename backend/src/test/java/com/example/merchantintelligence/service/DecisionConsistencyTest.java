package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DecisionConsistencyTest {
  private static final String OWNER = "decision-review";
  private static final String MID = "USER_decision_review";

  @Autowired CsvImportService csv;
  @Autowired CopilotService copilot;
  @Autowired MerchantGrowthDecisionEngine growth;
  @Autowired MerchantIntelligenceEngine intelligence;
  @Autowired MerchantFeatureExtractor extractor;
  @Autowired MlModelRegistry models;
  @Autowired MerchantUserRepository users;
  @Autowired TransactionRepository transactions;
  @Autowired ConsentService consent;

  private String panel() throws Exception {
    return Files.readString(Path.of("../demo-data/merchants/panel_demo_electronics.csv"));
  }

  private List<Transaction> parse(String data) throws Exception {
    return csv.parseCsvDetailed(MID, new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8))).transactions();
  }

  @Test
  void bothPathsGiveTheSamePanelAdviceAndApprovalOnlySimulatesIt() throws Exception {
    var now = LocalDateTime.now();
    var user = new MerchantUser(OWNER, "review@example.invalid", "Reviewer", null, "Shop", "GOOGLE", now, now);
    user.switchActiveMerchant(MID, "Shop");
    users.save(user);
    consent.grantConsent(OWNER, new ConsentRequest(true, true, true));
    transactions.saveAll(parse(panel().replace("PANEL-SYN-", "DECISION-")));

    var rec = copilot.analyzeAndRecommend(OWNER);
    var decision = growth.evaluateActiveMerchant(OWNER);
    assertThat(rec.reliabilityStatus()).isEqualTo("LOW_CONFIDENCE");
    assertThat(rec.recommendedAction()).isEqualTo("HIGH_TICKET_REVIEW");
    assertThat(decision.recommendedAction()).isEqualTo(rec.recommendedAction());
    assertThat(decision.selectedOpportunity()).isEqualTo(rec.recommendationCategory());
    assertThat(decision.rankedOptions()).noneMatch(MerchantGrowthDecisionEngine.ProductFitOption::eligible);
    assertThat(decision.suggestedNextAction()).isEqualTo(rec.actionRationale())
        .contains("simulation only", "No live product commitment", "12 QR", "8 BANK_TIMEOUT",
            "4 UPI_LIMIT_EXCEEDED", "Check payment status before retrying", "Only for UPI limit failures");
    assertThat(decision.recommendationRationale()).isEqualTo(rec.whyExplanation())
        .contains("class score", "training boundary", "does not estimate the probability of recovery");
    assertThat(rec.merchantBenefitSummary()).contains("Scenario assumes 65%", "Hypothetical");
    assertThat(rec.projectedRetainedMonthlyInr()).isEqualByComparingTo("70568.55");
    var approved = copilot.approveRecommendation(OWNER, rec.id());
    assertThat(approved.status()).isEqualTo("APPROVED");
    assertThat(approved.executionOutcome()).contains("Simulated Activation", "No live product commitment");
  }

  @Test
  void adviceFollowsRecordedReasonsAndOnlyInWindowFailedUpiContributes() throws Exception {
    String data = panel();
    var timeouts = growth.evaluate(null, MID, parse(data.replace("UPI_LIMIT_EXCEEDED", "BANK_TIMEOUT")));
    assertThat(timeouts.suggestedNextAction()).contains("12 BANK_TIMEOUT").doesNotContain("EMI", "card");
    var limits = growth.evaluate(null, MID, parse(data.replace("BANK_TIMEOUT", "UPI_LIMIT_EXCEEDED")));
    assertThat(limits.suggestedNextAction()).contains("12 UPI_LIMIT_EXCEEDED", "EMI or card eligibility")
        .doesNotContain("bank timeouts");
    var unknown = growth.evaluate(null, MID, parse(data.replace("BANK_TIMEOUT", "unverified@source")
        .replace("UPI_LIMIT_EXCEEDED", "")));
    assertThat(unknown.suggestedNextAction()).contains("12 other or unspecified")
        .doesNotContain("unverified@source", "bank timeouts", "EMI");

    var older = parse(data.replace("2026-12-16T18:26:00", "2026-09-16T18:26:00")
        .replace("6054.00,FAILED", "2000.00,FAILED"));
    assertThat(DecisionLedger.from(older).failures()).isEqualTo(new DecisionLedger.Failures(10, 7, 3, 10));
  }

  @Test
  void sparseAndUnsupportedProfilesNeverSurfaceProductsOrSimulationAdvice() throws Exception {
    var sparse = parse(panel()).subList(0, 3);
    var unsupported = parse(panel().replace("1018.00,SUCCESS", "99000000.00,SUCCESS"));
    for (var rows : List.of(sparse, unsupported)) {
      var decision = growth.evaluate(null, MID, rows);
      assertThat(decision.predictionReliability()).isEqualTo(
          rows == sparse ? "INSUFFICIENT_DATA" : "UNSUPPORTED_PROFILE");
      assertThat(decision.recommendedAction()).isEqualTo("NO_ACTION_REQUIRED");
      assertThat(decision.rankedOptions()).isEmpty();
      var features = extractor.extract(rows);
      var result = intelligence.analyze(features, models.predict(features), DecisionLedger.from(rows));
      assertThat(result.selected().recommendedAction()).isEqualTo(
          rows == sparse ? "INSUFFICIENT_DATA" : "NO_ACTION");
      assertThat(result.selected().projectedRetainedMonthlyInr()).isZero();
      assertThat(result.structuredEvidence().expectedOutcomes()).hasSize(1);
    }
  }

  @Test
  void noFailedUpiValueMeansNoRecoveryScenarioEvenWithFailedCardPayments() throws Exception {
    var rows = parse(panel().replace(",UPI,PAYTM_UPI_QR,", ",CARD,POS,")
        .replace(",UPI,OTHER_UPI_QR,", ",CARD,POS,"));
    var features = extractor.extract(rows);
    var prediction = models.predict(extractor.extract(parse(panel())));
    var result = intelligence.analyze(features, prediction, DecisionLedger.from(rows));
    assertThat(result.selected().recommendationCategory()).isEqualTo("HIGH_TICKET_RETENTION");
    assertThat(result.selected().projectedRetainedMonthlyInr()).isZero();
    assertThat(result.selected().benefitSummary())
        .isEqualTo("No failed >₹2,000 UPI attempts recorded; ₹0.00 UPI recovery scenario.");
    assertThat(result.selected().actionRationale()).doesNotContain("EMI", "bank timeouts");
  }
}
