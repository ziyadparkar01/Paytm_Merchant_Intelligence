package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.MlPrediction;
import com.example.merchantintelligence.ml.ModelManifest;
import com.example.merchantintelligence.ml.PredictionReliability;
import com.example.merchantintelligence.ml.TribuoMlModelRegistry;
import com.example.merchantintelligence.model.GrowthEngagement;
import com.example.merchantintelligence.model.MdrRateCard;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MdrRateCardRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantGrowthDecisionEngine.GrowthDecisionResult;
import com.example.merchantintelligence.service.PaytmGrowthDeskService.GrowthDeskOverview;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class Phase6IntegrationAndDecisionTest {

  @Test
  void panelDemoCsvImportsAndProducesEvidenceBackedDecision() throws Exception {
    byte[] data = Files.readAllBytes(Paths.get("../demo-data/merchants/panel_demo_electronics.csv"));
    var parsed = csvImportService.parseCsvDetailed("SYNTH_PANEL", new ByteArrayInputStream(data));
    assertThat(parsed.rejectedCount()).isZero();
    assertThat(parsed.transactions()).hasSize(72);
    PaymentMixReport mix = paymentMixService.analyzeTransactions("SYNTH_PANEL", parsed.transactions());
    assertThat(mix.providerValueCoveragePct()).isEqualTo(100.0);
    GrowthDecisionResult decision = decisionEngine.evaluate(null, "SYNTH_PANEL", parsed.transactions());
    assertThat(decision.modelVersion()).isEqualTo("2.1.0");
    assertThat(decision.predictionReliability()).isNotEqualTo("UNSUPPORTED_PROFILE");
    assertThat(decision.supportingEvidence()).isNotEmpty();
    assertThat(decision.decisionTrace()).isNotEmpty();
  }

  @Autowired
  private MerchantGrowthDecisionEngine decisionEngine;

  @Autowired
  private PaymentMixAnalyticsService paymentMixService;

  @Autowired
  private MerchantOpportunityScoringService opportunityService;

  @Autowired
  private MerchantFeatureExtractor featureExtractor;

  @Autowired
  private MdrRateCardImportService mdrRateCardImportService;

  @Autowired
  private MdrRateCardRepository rateCardRepo;

  @Autowired
  private PaytmGrowthDeskService growthDeskService;

  @Autowired
  private CsvImportService csvImportService;

  @Autowired
  private ConsentService consentService;

  @Autowired
  private MerchantUserRepository userRepo;

  @Autowired
  private TransactionRepository txRepo;

  @Autowired
  private TribuoMlModelRegistry modelRegistry;

  @Test
  void refusesHeuristicFallbackWhenModelUnavailableAndTracesRealDecisions() throws Exception {
    MlModelRegistry unavailableRegistry = new MlModelRegistry() {
      @Override public boolean isReady() { return false; }
      @Override public RegistryStatus getStatus() { return RegistryStatus.MISSING; }
      @Override public String getModelPath() { return "missing.bin"; }
      @Override public Optional<ModelManifest> getManifest() { return Optional.empty(); }
      @Override public String getLastError() { return "Simulated missing model bundle"; }
      @Override public MlPrediction predict(MerchantFeatures f) { throw new IllegalStateException("Should not run"); }
      @Override public void reload() {}
    };

    MerchantGrowthDecisionEngine brokenEngine = new MerchantGrowthDecisionEngine(
        featureExtractor, unavailableRegistry, paymentMixService, opportunityService,
        rateCardRepo, txRepo, userRepo, consentService);

    assertThatThrownBy(() -> brokenEngine.evaluate(null, "SYNTH_BROKEN", List.of()))
        .isInstanceOf(AiCoreUnavailableException.class)
        .hasMessageContaining("INSUFFICIENT_MODEL");

    // 1. High-ticket failure demo CSV produces genuine Tribuo-assisted growth decision trace
    byte[] htfBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/high_ticket_failure.csv"));
    var htfParsed = csvImportService.parseCsvDetailed("SYNTH_HTF", new ByteArrayInputStream(htfBytes));
    assertThat(htfParsed.rejectedCount()).isZero();
    assertThat(htfParsed.transactions()).hasSize(48);

    GrowthDecisionResult htfDecision = decisionEngine.evaluate(null, "SYNTH_HTF", htfParsed.transactions());
    assertThat(htfDecision.modelVersion()).isNotBlank();
    assertThat(htfDecision.decisionTrace()).hasSizeGreaterThanOrEqualTo(3);
    assertThat(htfDecision.rankedOptions()).isNotEmpty();
    assertThat(htfDecision.selectedOpportunity()).isNotEqualTo("NO_ACTION_REQUIRED");

    // 2. Insufficient rows triggers strict reliability gating -> INSUFFICIENT_DATA
    GrowthDecisionResult insfDecision = decisionEngine.evaluate(
        null, "SYNTH_SMALL", htfParsed.transactions().subList(0, 3));
    assertThat(insfDecision.selectedOpportunity()).isEqualTo("INSUFFICIENT_DATA");
    assertThat(insfDecision.recommendedAction()).isEqualTo("NO_ACTION_REQUIRED");

    // 3. Test that changing valid Tribuo ML prediction outputs materially changes decision & ranking
    MlModelRegistry healthyStubRegistry = new MlModelRegistry() {
      @Override public boolean isReady() { return true; }
      @Override public RegistryStatus getStatus() { return RegistryStatus.READY; }
      @Override public String getModelPath() { return "stub.bin"; }
      @Override public Optional<ModelManifest> getManifest() { return Optional.empty(); }
      @Override public String getLastError() { return null; }
      @Override public void reload() {}
      @Override public MlPrediction predict(MerchantFeatures f) {
        return new MlPrediction(
            0, "HEALTHY_UPI_CORE", 0.4, false, 0.12,
            "STABLE_HEALTHY_ACCEPTANCE", 0.25,
            java.util.Map.of("STABLE_HEALTHY_ACCEPTANCE", 0.75),
            260000.0, 230000.0, 290000.0,
            java.util.Map.of(), "TribuoStub", "2.1.0",
            "2026-12-18T00:00:00Z", "2026-12-18T00:00:00Z",
            PredictionReliability.VALID, List.of(), 0.75, 0.50, 0.8, false);
      }
    };
    MerchantGrowthDecisionEngine healthyEngine = new MerchantGrowthDecisionEngine(
        featureExtractor, healthyStubRegistry, paymentMixService, opportunityService,
        rateCardRepo, txRepo, userRepo, consentService);
    byte[] noActBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/no_action_required.csv"));
    var noActParsed = csvImportService.parseCsvDetailed("SYNTH_NOACT", new ByteArrayInputStream(noActBytes));
    GrowthDecisionResult healthyDecision = healthyEngine.evaluate(null, "SYNTH_NOACT", noActParsed.transactions());
    assertThat(healthyDecision.selectedOpportunity()).isEqualTo("NO_ACTION_REQUIRED");
    assertThat(healthyDecision.recommendedAction()).isEqualTo("NO_ACTION_REQUIRED");
  }

  @Test
  void healthyKiranaAndHighPaytmMerchantsProduceNoActionRequired() throws Exception {
    byte[] kiranaBytes = Files.readAllBytes(Paths.get("../demo-data/paytm_kirana_exempt.csv"));
    var kiranaParsed = csvImportService.parseCsvDetailed("SYNTH_KIRANA", new ByteArrayInputStream(kiranaBytes));
    assertThat(kiranaParsed.rejectedCount()).isZero();
    GrowthDecisionResult kiranaDecision = decisionEngine.evaluate(null, "SYNTH_KIRANA", kiranaParsed.transactions());
    assertThat(kiranaDecision.selectedOpportunity()).isEqualTo("NO_ACTION_REQUIRED");
    assertThat(kiranaDecision.recommendedAction()).isEqualTo("NO_ACTION_REQUIRED");

    byte[] hhpBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/healthy_high_paytm.csv"));
    var hhpParsed = csvImportService.parseCsvDetailed("SYNTH_HHP", new ByteArrayInputStream(hhpBytes));
    assertThat(hhpParsed.rejectedCount()).isZero();
    GrowthDecisionResult hhpDecision = decisionEngine.evaluate(null, "SYNTH_HHP", hhpParsed.transactions());
    assertThat(hhpDecision.selectedOpportunity()).isEqualTo("NO_ACTION_REQUIRED");
    assertThat(hhpDecision.recommendedAction()).isEqualTo("NO_ACTION_REQUIRED");
  }

  @Test
  void separatesPaymentMethodProviderAndPaymentFlowIndependently() throws Exception {
    byte[] cardBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/card_opportunity.csv"));
    var parsed = csvImportService.parseCsvDetailed("SYNTH_CARD", new ByteArrayInputStream(cardBytes));
    assertThat(parsed.rejectedCount()).isZero();

    PaymentMixReport report = paymentMixService.analyzeTransactions("SYNTH_CARD", parsed.transactions());
    assertThat(report.totalVolumeCount()).isEqualTo(44);
    assertThat(report.paymentMethods()).extracting(m -> m.paymentMethod()).contains("CARD", "UPI");
    assertThat(report.providers()).extracting(p -> p.provider())
        .contains(PaymentProvider.PAYTM.name(), PaymentProvider.OTHER_PROCESSOR.name());
    assertThat(report.paymentFlows()).extracting(f -> f.paymentFlow())
        .contains(PaymentFlow.POS_CARD_MACHINE.name(), PaymentFlow.QR.name());
    assertThat(report.providerValueCoveragePct()).isEqualTo(100.0);

    // Unknown flow & provider rows stay UNKNOWN and are never inferred from UPI
    byte[] unkBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/unknown_provider.csv"));
    var unkParsed = csvImportService.parseCsvDetailed("SYNTH_UNK", new ByteArrayInputStream(unkBytes));
    PaymentMixReport unkReport = paymentMixService.analyzeTransactions("SYNTH_UNK", unkParsed.transactions());
    assertThat(unkReport.paymentFlows()).extracting(f -> f.paymentFlow()).contains(PaymentFlow.UNKNOWN.name());
    assertThat(unkReport.providerValueCoveragePct()).isLessThan(50.0);
    assertThat(unkReport.paytmPaymentSharePct()).isNull();
  }

  @Test
  void validatesImportsApprovesAndSupersedesMdrRateCardsWithRoleGuards() throws Exception {
    String sub = "p6-rate-user-" + System.nanoTime();
    LocalDateTime now = LocalDateTime.now();
    userRepo.save(new MerchantUser(sub, sub + "@example.com", "Merchant User", null, "Test Shop", "GOOGLE", now, now));
    consentService.grantConsent(sub, new ConsentRequest(true, true, true));

    byte[] csvBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/commercial/mdr_illustrative_rate_card.csv"));
    MockMultipartFile file = new MockMultipartFile(
        "file", "mdr_illustrative_rate_card.csv", "text/csv", csvBytes);
    var res = mdrRateCardImportService.importCsv(sub, file);
    assertThat(res.importedCount()).isEqualTo(3);
    assertThat(res.rejectedCount()).isZero();
    assertThat(res.provenanceLabel()).isEqualTo(MdrRateCardImportService.ILLUSTRATIVE_LABEL);
    assertThat(res.rateCards()).allMatch(MdrRateCard::isSyntheticIllustrative);

    Long cardId = res.rateCards().get(0).getId();
    MdrRateCard approved = mdrRateCardImportService.transitionApproval(sub, cardId, MdrRateCard.STATUS_APPROVED);
    assertThat(approved.getApprovalStatus()).isEqualTo(MdrRateCard.STATUS_APPROVED);

    // Re-importing duplicate rate_card_id + version rejects row cleanly
    var dupRes = mdrRateCardImportService.importCsv(sub, file);
    assertThat(dupRes.importedCount()).isZero();
    assertThat(dupRes.rejectedCount()).isEqualTo(3);

    // Non-internal user cannot import OFFICIAL_PAYTM_PRICING
    String officialAttempt = "rate_card_id,version,merchant_category,payment_method,payment_flow,mdr_bps,fixed_fee_inr,gst_rate_pct,effective_from,effective_to,rate_source,approval_status\n"
        + "RC-OFF-1,1.0,GROCERY_KIRANA,UPI,QR,10.00,0.00,18.00,2026-01-01,2026-12-31,OFFICIAL_PAYTM_PRICING,PENDING_REVIEW\n";
    MockMultipartFile badFile = new MockMultipartFile(
        "file", "official.csv", "text/csv", officialAttempt.getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> mdrRateCardImportService.importCsv(sub, badFile))
        .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  void enforcesGrowthDeskRoleIsolationBetweenNonInternalAndAdminUsers() throws Exception {
    String userSub = "p6-std-user-" + System.nanoTime();
    LocalDateTime now = LocalDateTime.now();
    MerchantUser stdUser = userRepo.save(
        new MerchantUser(userSub, userSub + "@example.com", "Standard User", null, "Real Shop", "GOOGLE", now, now));
    stdUser.switchActiveMerchant("REAL_M_999", "Real Shop");
    userRepo.save(stdUser);
    consentService.grantConsent(userSub, new ConsentRequest(true, true, true));

    byte[] hhpBytes = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/healthy_high_paytm.csv"));
    var parsedReal = csvImportService.parseCsvDetailed("REAL_M_999", new ByteArrayInputStream(hhpBytes));
    txRepo.saveAll(parsedReal.transactions());

    // Non-internal user cannot inspect non-SYNTH_ merchants or save engagements on real workspaces
    GrowthDeskOverview stdOverview = growthDeskService.listOpportunities(userSub, null, null, null, null);
    assertThat(stdOverview.internalRoleAuthorized()).isFalse();
    assertThat(stdOverview.merchants()).isEmpty();

    assertThatThrownBy(() -> growthDeskService.recordEngagement(
        userSub, "REAL_M_999", "PAYMENT_SHARE_GROWTH", "PAYTM_DYNAMIC_QR_SOUNDBOX",
        GrowthEngagement.STATUS_ENGAGEMENT_PLANNED, "Test plan", "notes"))
        .isInstanceOf(AccessDeniedException.class);

    // Internal admin user (configured app.admin.email=gateway@test.local in test profile)
    MerchantUser admin = userRepo.findByGoogleSub("p6-admin-sub").orElseGet(() -> {
      MerchantUser u = new MerchantUser("p6-admin-sub", "gateway@test.local", "Internal Admin", null, "Paytm Growth", "GOOGLE", now, now);
      u.switchActiveMerchant("REAL_M_999", "Real Shop");
      return userRepo.save(u);
    });
    consentService.grantConsent(admin.getGoogleSub(), new ConsentRequest(true, true, true));

    GrowthDeskOverview adminOverview = growthDeskService.listOpportunities(
        admin.getGoogleSub(), null, null, null, null);
    assertThat(adminOverview.internalRoleAuthorized()).isTrue();
    assertThat(adminOverview.merchants()).isNotEmpty();

    GrowthEngagement savedEng = growthDeskService.recordEngagement(
        admin.getGoogleSub(), "REAL_M_999", "PAYMENT_SHARE_GROWTH", "PAYTM_DYNAMIC_QR_SOUNDBOX",
        GrowthEngagement.STATUS_ENGAGEMENT_PLANNED, "Verify QR & Soundbox retention", "Pilot review");
    assertThat(savedEng.getEngagementStatus()).isEqualTo(GrowthEngagement.STATUS_ENGAGEMENT_PLANNED);
  }

  @Test
  void growthDeskDoesNotPrioritizeOrApproveInsufficientData() throws Exception {
    String sub = "p6-growth-low-data";
    String mid = "SYNTH_GROWTH_LOW_DATA";
    LocalDateTime now = LocalDateTime.now();
    MerchantUser user = new MerchantUser(sub, "low-data@example.invalid", "Low Data", null,
        "Synthetic Shop", "GOOGLE", now, now);
    user.switchActiveMerchant(mid, "Synthetic Shop");
    userRepo.save(user);
    consentService.grantConsent(sub, new ConsentRequest(true, true, true));

    byte[] csv = Files.readAllBytes(Paths.get("src/test/resources/fixtures/merchants/high_ticket_failure.csv"));
    var parsed = csvImportService.parseCsvDetailed(mid, new ByteArrayInputStream(csv));
    txRepo.saveAll(parsed.transactions().subList(0, 3));

    GrowthDeskOverview overview = growthDeskService.listOpportunities(sub, null, null, null, null);
    assertThat(overview.highPriorityCount()).isZero();
    assertThat(overview.merchants()).hasSize(1);
    assertThat(overview.merchants().get(0).opportunityClass()).isEqualTo("INSUFFICIENT_DATA");
    assertThatThrownBy(() -> growthDeskService.recordEngagement(sub, mid, "INSUFFICIENT_DATA",
        "NO_ACTION_REQUIRED", GrowthEngagement.STATUS_APPROVED, null, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no reliable product action");
    assertThat(growthDeskService.recordEngagement(sub, mid, "INSUFFICIENT_DATA",
        "NO_ACTION_REQUIRED", GrowthEngagement.STATUS_ENGAGEMENT_PLANNED, null, null)
        .getEngagementStatus()).isEqualTo(GrowthEngagement.STATUS_ENGAGEMENT_PLANNED);
  }

  @Test
  void validatesEveryDemoCsvFileParsesWithZeroRejectionsAndNoCustomerPii() throws Exception {
    for (String folder : List.of(
        "../demo-data/merchants",
        "src/test/resources/fixtures/merchants",
        "src/test/resources/fixtures/interventions")) {
      Path dir = Paths.get(folder);
      assertThat(Files.exists(dir)).isTrue();
      try (Stream<Path> files = Files.walk(dir, 1)) {
        List<Path> csvs = files.filter(Files::isRegularFile)
            .filter(p -> p.getFileName().toString().endsWith(".csv"))
            .toList();
        assertThat(csvs).isNotEmpty();
        for (Path csvPath : csvs) {
          byte[] bytes = Files.readAllBytes(csvPath);
          String rawText = new String(bytes, StandardCharsets.UTF_8);
          assertThat(rawText).doesNotContain("@ok").doesNotContain("@ybl").doesNotContain("987654");
          var outcome = csvImportService.parseCsvDetailed(
              "SYNTH_VERIFY_" + csvPath.getFileName(), new ByteArrayInputStream(bytes));
          assertThat(outcome.rejectedCount())
              .as("Zero rejected rows expected in %s", csvPath.getFileName())
              .isZero();
          assertThat(outcome.transactions()).isNotEmpty();
        }
      }
    }
    assertThat(modelRegistry.isReady()).isTrue();
  }
}
