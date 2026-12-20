package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationRequest;
import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationResponse;
import com.example.merchantintelligence.dto.PaymentMixPayload.MerchantOpportunityScore;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.dto.PaymentMixPayload.ProviderStat;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentMixAndCommercialTest {

  @Autowired
  private PaymentMixAnalyticsService paymentMixService;

  @Autowired
  private MerchantOpportunityScoringService opportunityScoringService;

  @Autowired
  private MdrScenarioSimulatorService mdrSimulatorService;

  @Autowired
  private MerchantFeatureExtractor featureExtractor;

  @Autowired
  private TransactionRepository txRepo;

  @Autowired
  private MerchantUserRepository userRepo;

  @Autowired
  private JwtSessionService jwtSessionService;

  @Autowired
  private MockMvc mockMvc;

  private Transaction tx(
      String ref,
      String customer,
      String method,
      String channel,
      String amount,
      String status,
      String provider,
      LocalDateTime time) {
    Transaction t = new Transaction(
        "USER_pm_test",
        ref,
        customer,
        method,
        channel,
        new BigDecimal(amount),
        BigDecimal.ZERO,
        "SUCCESS".equalsIgnoreCase(status) ? new BigDecimal(amount) : BigDecimal.ZERO,
        status,
        "FAILED".equalsIgnoreCase(status) ? "BANK_DECLINE" : null,
        "SUCCESS".equalsIgnoreCase(status) ? "SETTLED" : "NOT_APPLICABLE",
        null,
        time,
        "SUCCESS".equalsIgnoreCase(status) ? time.plusHours(12) : null);
    t.setPaymentProvider(provider);
    return t;
  }

  @Test
  void unknownProviderBelowThresholdWithholdsPaytmShareAndProviderSuccessRateUnder3() {
    LocalDateTime base = LocalDateTime.of(2026, 8, 1, 10, 0);
    List<Transaction> rows = List.of(
        // Consumer outgoing rows that must be filtered out
        tx("OUT-1", "Paid to Rahul", "UPI", "GPAY_SENT", "5000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base),
        tx("OUT-2", "Electricity Bill", "UPI", "PAYTM_PAID", "1500.00", "SUCCESS", "PAYTM", base.plusMinutes(5)),
        // 1 Paytm row (20% value coverage, 1/5 count coverage -> < 30% threshold, and < 3 txns for successRate)
        tx("IN-1", "Customer A", "UPI", "PAYTM_QR", "200.00", "SUCCESS", "PAYTM", base.plusHours(1)),
        tx("IN-2", "Customer B", "UPI", "UPI", "200.00", "SUCCESS", "UNKNOWN", base.plusHours(2)),
        tx("IN-3", "Customer C", "UPI", "UPI", "200.00", "SUCCESS", "UNKNOWN", base.plusHours(3)),
        tx("IN-4", "Customer D", "UPI", "UPI", "200.00", "SUCCESS", "UNKNOWN", base.plusHours(4)),
        tx("IN-5", "Customer E", "CARD", "POS_CARD", "200.00", "FAILED", "UNKNOWN", base.plusHours(5))
    );

    PaymentMixReport report = paymentMixService.analyzeTransactions("USER_pm_test", rows);

    assertThat(report.totalVolumeCount()).isEqualTo(5);
    assertThat(report.successfulCount()).isEqualTo(4);
    assertThat(report.totalValueInr()).isEqualByComparingTo("1000.00");
    assertThat(report.eligibleValueInr()).isEqualByComparingTo("800.00");
    assertThat(report.classifiedCount()).isEqualTo(1);
    assertThat(report.classifiedEligibleValueInr()).isEqualByComparingTo("200.00");
    assertThat(report.providerValueCoveragePct()).isEqualTo(25.0);
    assertThat(report.providerCountCoveragePct()).isEqualTo(20.0);
    assertThat(report.paytmPaymentSharePct()).isNull();
    assertThat(report.otherProviderSharePct()).isNull();
    assertThat(report.paytmShareExplanation()).contains("30.0%");
    assertThat(report.unknownProviderSharePct()).isEqualTo(75.0);

    ProviderStat paytmStat = report.providers().stream()
        .filter(p -> "PAYTM".equals(p.provider()))
        .findFirst()
        .orElseThrow();
    assertThat(paytmStat.count()).isEqualTo(1);
    assertThat(paytmStat.successRatePct()).isNull();
    assertThat(paytmStat.successRateNote()).contains("requires at least 3");
  }

  @Test
  void distinguishesValueShareFromCountShareAndCoverage() {
    LocalDateTime base = LocalDateTime.of(2026, 8, 2, 10, 0);
    // 1 high-value PAYTM txn (₹800), 3 low-value OTHER_UPI_PROVIDER txns (₹200 total => ₹600? Let's make 100+50+50=200),
    // 1 UNKNOWN failed txn (₹500).
    // Eligible value = 1000.00; Classified eligible = 1000.00 (100% value coverage, 80% count coverage)
    // Paytm value share = 800 / 1000 = 80.0%, Paytm count share among classified = 1 / 4 = 25.0%!
    List<Transaction> rows = List.of(
        tx("V-1", "Cust 1", "UPI", "PAYTM_QR", "800.00", "SUCCESS", "PAYTM", base),
        tx("V-2", "Cust 2", "UPI", "GPAY", "100.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(1)),
        tx("V-3", "Cust 3", "UPI", "PHONEPE", "50.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(2)),
        tx("V-4", "Cust 4", "UPI", "PHONEPE", "50.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(3)),
        tx("V-5", "Cust 5", "CARD", "CARD_POS", "500.00", "FAILED", "UNKNOWN", base.plusHours(4))
    );

    PaymentMixReport report = paymentMixService.analyzeTransactions("USER_pm_test", rows);

    assertThat(report.providerValueCoveragePct()).isEqualTo(100.0);
    assertThat(report.providerCountCoveragePct()).isEqualTo(80.0);
    assertThat(report.paytmPaymentSharePct()).isEqualTo(80.0);
    assertThat(report.paytmCountSharePct()).isEqualTo(25.0);
    assertThat(report.otherProviderSharePct()).isEqualTo(20.0);
    assertThat(report.unknownProviderSharePct()).isEqualTo(0.0);
    assertThat(report.avgTicketInr()).isEqualByComparingTo("300.00");

    ProviderStat otherStat = report.providers().stream()
        .filter(p -> "OTHER_UPI_PROVIDER".equals(p.provider()))
        .findFirst()
        .orElseThrow();
    assertThat(otherStat.count()).isEqualTo(3);
    assertThat(otherStat.successRatePct()).isEqualTo(100.0);
    assertThat(otherStat.valueShareOfAllPct()).isEqualTo(13.33);
    assertThat(otherStat.countShareOfAllPct()).isEqualTo(60.0);
  }

  @Test
  void detectsHistoricalPaymentMixAlertsAcrossHalves() {
    LocalDateTime base = LocalDateTime.of(2026, 8, 1, 9, 0);
    List<Transaction> rows = new ArrayList<>();
    // Earlier half (6 txns): 5 PAYTM UPI SUCCESS (5000), 1 OTHER_UPI_PROVIDER CARD SUCCESS (500)
    for (int i = 0; i < 5; i++) {
      rows.add(tx("E-" + i, "Cust E" + i, "UPI", "PAYTM_QR", "1000.00", "SUCCESS", "PAYTM", base.plusDays(i)));
    }
    rows.add(tx("E-5", "Cust E5", "CARD", "POS", "500.00", "SUCCESS", "OTHER_PROCESSOR", base.plusDays(5)));

    // Recent half (6 txns): 1 PAYTM UPI SUCCESS (500), 3 OTHER_UPI_PROVIDER UPI/CARD, 2 CARD FAILED
    rows.add(tx("R-0", "Cust R0", "UPI", "PAYTM_QR", "500.00", "SUCCESS", "PAYTM", base.plusDays(10)));
    rows.add(tx("R-1", "Cust R1", "UPI", "PHONEPE", "1000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusDays(11)));
    rows.add(tx("R-2", "Cust R2", "CARD", "RAZORPAY", "1500.00", "SUCCESS", "OTHER_PROCESSOR", base.plusDays(12)));
    rows.add(tx("R-3", "Cust R3", "CARD", "RAZORPAY", "1500.00", "SUCCESS", "OTHER_PROCESSOR", base.plusDays(13)));
    rows.add(tx("R-4", "Cust R4", "CARD", "RAZORPAY", "1000.00", "FAILED", "OTHER_PROCESSOR", base.plusDays(14)));
    rows.add(tx("R-5", "Cust R5", "CARD", "RAZORPAY", "1000.00", "FAILED", "OTHER_PROCESSOR", base.plusDays(15)));

    // Wait: earlier half had only 1 CARD txn (count >= 2 check for method failure). Let's add 1 more earlier CARD SUCCESS so CARD has 2 earlier & 4 recent!
    rows.add(tx("E-6", "Cust E6", "CARD", "POS", "500.00", "SUCCESS", "OTHER_PROCESSOR", base.plusDays(6)));
    // And add 1 more recent OTHER_PROCESSOR CARD SUCCESS to keep halves balanced (7 vs 7)
    rows.add(tx("R-6", "Cust R6", "CARD", "RAZORPAY", "1000.00", "SUCCESS", "OTHER_PROCESSOR", base.plusDays(16)));

    PaymentMixReport report = paymentMixService.analyzeTransactions("USER_pm_test", rows);

    assertThat(report.alerts()).extracting(a -> a.alertKey())
        .contains(
            "DECLINING_PAYTM_SHARE",
            "INCREASING_COMPETITOR_SHARE",
            "UPI_VS_CARD_SHIFT",
            "METHOD_FAILURE_INCREASE_CARD");
    assertThat(report.alerts()).allMatch(a -> "5.0.0".equals(a.calculationVersion()));
  }

  @Test
  void shareTrendSignalsObservedPaytmShareDeclineAndWithholdsWhenInsufficient() {
    LocalDateTime base = LocalDateTime.of(2026, 9, 1, 9, 0);
    List<Transaction> declining = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      declining.add(tx("T-E" + i, "Cust E" + i, "UPI", "PAYTM_QR", "1000.00",
          "SUCCESS", "PAYTM", base.plusDays(i)));
      declining.add(tx("T-R" + i, "Cust R" + i, "UPI", "PHONEPE", "1000.00",
          "SUCCESS", "OTHER_UPI_PROVIDER", base.plusDays(10 + i)));
    }
    var trend = paymentMixService.analyzeTransactions("USER_pm_test", declining).shareTrend();
    assertThat(trend.status()).isEqualTo("DECLINING");
    assertThat(trend.earlierSharePct()).isEqualTo(100.0);
    assertThat(trend.recentSharePct()).isEqualTo(0.0);
    assertThat(trend.changePp()).isEqualTo(-100.0);
    assertThat(trend.evidenceSummary()).contains("5 earlier and 5 recent receipts");
    assertThat(trend.disclosure()).contains("Not a forecast", "not proof of cash switching");

    List<Transaction> tooShort = List.of(
        tx("S-1", "C1", "UPI", "PAYTM_QR", "1000.00", "SUCCESS", "PAYTM", base),
        tx("S-2", "C2", "UPI", "PHONEPE", "1000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(1)));
    assertThat(paymentMixService.analyzeTransactions("USER_pm_test", tooShort).shareTrend().status())
        .isEqualTo("INSUFFICIENT_DATA");
  }

  @Test
  void opportunityScoringClassifiesInsufficientAndCommercialOpportunitiesWithoutSwitchClaims() {
    LocalDateTime base = LocalDateTime.of(2026, 8, 10, 10, 0);

    // 1. Insufficient provider data (< 30% coverage)
    List<Transaction> unknownHeavy = List.of(
        tx("U-1", "C1", "UPI", "PAYTM_QR", "100.00", "SUCCESS", "PAYTM", base),
        tx("U-2", "C2", "UPI", "UPI", "500.00", "SUCCESS", "UNKNOWN", base.plusHours(1)),
        tx("U-3", "C3", "UPI", "UPI", "500.00", "SUCCESS", "UNKNOWN", base.plusHours(2)),
        tx("U-4", "C4", "UPI", "UPI", "500.00", "SUCCESS", "UNKNOWN", base.plusHours(3)),
        tx("U-5", "C5", "UPI", "UPI", "500.00", "SUCCESS", "UNKNOWN", base.plusHours(4))
    );
    PaymentMixReport unknownMix = paymentMixService.analyzeTransactions("USER_pm_test", unknownHeavy);
    MerchantFeatures unknownFeatures = featureExtractor.extract(unknownHeavy);
    MerchantOpportunityScore insufficientScore =
        opportunityScoringService.score(unknownMix, unknownFeatures, null);

    assertThat(insufficientScore.opportunityClass()).isEqualTo("INSUFFICIENT_PROVIDER_DATA");
    assertThat(insufficientScore.heuristicScore()).isTrue();
    assertThat(insufficientScore.scoringMethodology()).isEqualTo("DETERMINISTIC_HEURISTIC_V1");
    assertThat(insufficientScore.reliability()).isEqualTo("INSUFFICIENT_DATA");
    assertThat(insufficientScore.missingData()).isNotEmpty();

    // 2. Low Paytm share opportunity (explicit non-Paytm providers)
    List<Transaction> lowPaytm = List.of(
        tx("L-1", "C1", "UPI", "PAYTM_QR", "5000.00", "SUCCESS", "PAYTM", base),
        tx("L-2", "C2", "UPI", "GPAY", "15000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(1)),
        tx("L-3", "C3", "UPI", "PHONEPE", "15000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(2)),
        tx("L-4", "C4", "UPI", "PHONEPE", "15000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(3)),
        tx("L-5", "C5", "UPI", "GPAY", "10000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(4))
    );
    PaymentMixReport lowPaytmMix = paymentMixService.analyzeTransactions("USER_pm_test", lowPaytm);
    MerchantOpportunityScore lowPaytmScore =
        opportunityScoringService.score(lowPaytmMix, featureExtractor.extract(lowPaytm), null);

    assertThat(lowPaytmScore.opportunityClass()).isEqualTo("LOW_PAYTM_SHARE_OPPORTUNITY");
    assertThat(lowPaytmScore.priorityLevel()).isEqualTo("HIGH");
    assertThat(lowPaytmScore.score()).isBetween(0, 100);
    assertThat(lowPaytmScore.suggestedNextAction().toLowerCase()).doesNotContain("will switch to paytm");

    // 3. High Paytm share retention
    List<Transaction> highPaytm = List.of(
        tx("H-1", "C1", "UPI", "PAYTM_QR", "10000.00", "SUCCESS", "PAYTM", base),
        tx("H-2", "C2", "UPI", "PAYTM_QR", "10000.00", "SUCCESS", "PAYTM", base.plusHours(1)),
        tx("H-3", "C3", "UPI", "PAYTM_QR", "10000.00", "SUCCESS", "PAYTM", base.plusHours(2)),
        tx("H-4", "C4", "UPI", "PAYTM_QR", "10000.00", "SUCCESS", "PAYTM", base.plusHours(3)),
        tx("H-5", "C5", "UPI", "GPAY", "5000.00", "SUCCESS", "OTHER_UPI_PROVIDER", base.plusHours(4))
    );
    PaymentMixReport highPaytmMix = paymentMixService.analyzeTransactions("USER_pm_test", highPaytm);
    MerchantOpportunityScore highPaytmScore =
        opportunityScoringService.score(highPaytmMix, featureExtractor.extract(highPaytm), null);

    assertThat(highPaytmScore.opportunityClass()).isEqualTo("HIGH_PAYTM_SHARE_RETENTION");
  }

  @Test
  void mdrSimulatorUsesExactBigDecimalMathAndReturnsNullForMissingInputs() {
    // Full inputs with break-even:
    // Volume = 100000.00, existing = 100 bps (1.00%), proposed = 80 bps (0.80%),
    // processingCost = 40 bps (0.40%), incentive = 100.00, otherCost = 100.00, gst = 18%
    // Current fee = 1000.00; Proposed fee = 800.00; Savings = 200.00
    // Current fee w/ GST = 1180.00; Proposed fee w/ GST = 944.00
    // Current Paytm contribution = 1000.00 - 400.00 = 600.00
    // Proposed gross revenue (with 25000 additional vol => 125000) = 125000 * 80 / 10000 = 1000.00
    // Proposed Paytm contribution = 1000.00 - (125000 * 40 / 10000 = 500.00) - 100.00 - 100.00 = 300.00
    // Break-even incremental volume:
    // Gap = 200.00 (MDR reduction) + 100.00 (incentive) + 100.00 (otherCost) = 400.00
    // Unit margin = 80 - 40 = 40 bps (0.0040) => Break-even = 400.00 / 0.0040 = 100000.00
    MdrSimulationResponse full = mdrSimulatorService.simulate(new MdrSimulationRequest(
        new BigDecimal("100"),
        new BigDecimal("80"),
        new BigDecimal("100000"),
        "CARD",
        new BigDecimal("25000"),
        new BigDecimal("100"),
        new BigDecimal("40"),
        new BigDecimal("100"),
        new BigDecimal("18")));

    assertThat(full.merchantCurrentFeeInr()).isEqualByComparingTo("1000.00");
    assertThat(full.merchantProposedFeeInr()).isEqualByComparingTo("800.00");
    assertThat(full.merchantEstimatedSavingsInr()).isEqualByComparingTo("200.00");
    assertThat(full.merchantCurrentFeeWithGstInr()).isEqualByComparingTo("1180.00");
    assertThat(full.merchantProposedFeeWithGstInr()).isEqualByComparingTo("944.00");
    assertThat(full.paytmGrossRevenueCurrentInr()).isEqualByComparingTo("1000.00");
    assertThat(full.paytmGrossRevenueProposedInr()).isEqualByComparingTo("1000.00");
    assertThat(full.paytmContributionCurrentInr()).isEqualByComparingTo("600.00");
    assertThat(full.paytmContributionProposedInr()).isEqualByComparingTo("300.00");
    assertThat(full.breakEvenIncrementalVolumeInr()).isEqualByComparingTo("100000.00");
    assertThat(full.calculationVersion()).isEqualTo("5.0.0");

    // Missing processingCostBps & gstRatePct -> contributions, GST fees, and break-even must be null
    MdrSimulationResponse partial = mdrSimulatorService.simulate(new MdrSimulationRequest(
        new BigDecimal("100"),
        new BigDecimal("80"),
        new BigDecimal("100000"),
        "CARD",
        null,
        null,
        null,
        null,
        null));

    assertThat(partial.merchantCurrentFeeInr()).isEqualByComparingTo("1000.00");
    assertThat(partial.merchantProposedFeeInr()).isEqualByComparingTo("800.00");
    assertThat(partial.merchantEstimatedSavingsInr()).isEqualByComparingTo("200.00");
    assertThat(partial.merchantCurrentFeeWithGstInr()).isNull();
    assertThat(partial.merchantProposedFeeWithGstInr()).isNull();
    assertThat(partial.paytmContributionCurrentInr()).isNull();
    assertThat(partial.paytmContributionProposedInr()).isNull();
    assertThat(partial.breakEvenIncrementalVolumeInr()).isNull();
    assertThat(partial.missingInputs()).contains("processingCostBps", "gstRatePct");

    // proposedMdrBps <= processingCostBps -> break-even must be null with explanation
    MdrSimulationResponse negativeMargin = mdrSimulatorService.simulate(new MdrSimulationRequest(
        new BigDecimal("100"),
        new BigDecimal("40"),
        new BigDecimal("100000"),
        "CARD",
        null,
        null,
        new BigDecimal("40"),
        null,
        null));
    assertThat(negativeMargin.breakEvenIncrementalVolumeInr()).isNull();
    assertThat(negativeMargin.breakEvenStatus()).contains("must exceed processingCostBps");

    // Negative input validation
    assertThatThrownBy(() -> mdrSimulatorService.simulate(new MdrSimulationRequest(
        new BigDecimal("-1"), new BigDecimal("50"), new BigDecimal("1000"),
        "CARD", null, null, null, null, null)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void controllerEnforcesAuthConsentAndServesPaymentMixEndpoints() throws Exception {
    String sub = "PM-CTRL-SUB";
    String mid = "USER_pm_ctrl";
    MerchantUser user = userRepo.findByGoogleSub(sub).orElseGet(() -> {
      MerchantUser u = new MerchantUser(
          sub, "pm-ctrl@test.local", "PM Merchant", null, "PM Store", "GOOGLE",
          LocalDateTime.now(), LocalDateTime.now());
      u.switchActiveMerchant(mid, "PM Store");
      return userRepo.save(u);
    });
    String auth = "Bearer " + jwtSessionService.issueToken(user);

    // 1. Unauthenticated -> 401
    mockMvc.perform(get("/api/copilot/payment-mix"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/copilot/opportunity-score"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(post("/api/copilot/mdr/simulate")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}"))
        .andExpect(status().isUnauthorized());

    // 2. Authenticated without DPDP consent -> 403
    mockMvc.perform(get("/api/copilot/payment-mix").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/opportunity-score").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(post("/api/copilot/mdr/simulate")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}"))
        .andExpect(status().isForbidden());

    // 3. Grant consent and seed transactions -> 200 OK
    mockMvc.perform(post("/api/consent")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());

    if (txRepo.countByMerchantId(mid) == 0) {
      LocalDateTime now = LocalDateTime.now();
      for (int i = 0; i < 6; i++) {
        Transaction t = new Transaction(
            mid, "PM-CTRL-" + i, "Buyer " + i, "UPI", "PAYTM_QR",
            new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("1000.00"),
            "SUCCESS", null, "SETTLED", "S-" + i, now.minusDays(i + 1L), now.minusDays(i));
        t.setPaymentProvider(i < 2 ? "PAYTM" : "OTHER_UPI_PROVIDER");
        txRepo.save(t);
      }
    }

    mockMvc.perform(get("/api/copilot/payment-mix").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalVolumeCount").value(6))
        .andExpect(jsonPath("$.providerValueCoveragePct").value(100.0))
        .andExpect(jsonPath("$.paytmPaymentSharePct").value(33.33))
        .andExpect(jsonPath("$.calculationVersion").value("6.0.0"));

    mockMvc.perform(get("/api/copilot/opportunity-score").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.opportunityClass").value("LOW_PAYTM_SHARE_OPPORTUNITY"))
        .andExpect(jsonPath("$.heuristicScore").value(true))
        .andExpect(jsonPath("$.scoringMethodology").value("DETERMINISTIC_HEURISTIC_V1"));

    mockMvc.perform(post("/api/copilot/mdr/simulate")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {
                  "existingMdrBps": 120,
                  "proposedMdrBps": 90,
                  "eligibleVolumeInr": 100000,
                  "paymentMethod": "CARD",
                  "processingCostBps": 50
                }
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.merchantCurrentFeeInr").value(1200.00))
        .andExpect(jsonPath("$.merchantProposedFeeInr").value(900.00))
        .andExpect(jsonPath("$.merchantEstimatedSavingsInr").value(300.00))
        .andExpect(jsonPath("$.breakEvenIncrementalVolumeInr").value(75000.00))
        .andExpect(jsonPath("$.merchantCurrentFeeWithGstInr").doesNotExist());
  }
}
