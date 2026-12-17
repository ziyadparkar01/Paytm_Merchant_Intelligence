package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MlModelRegistry;
import com.example.merchantintelligence.ml.TribuoMlModelRegistry;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantConsent;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantConsentRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.DefaultResourceLoader;

@ExtendWith(MockitoExtension.class)
class CopilotServiceTest {

  private static final String SUB = "GOOGLE-MERCHANT-SUB";
  private static final String MID = "USER_merchant01";

  @Mock
  private TransactionRepository txRepo;

  @Mock
  private MerchantUserRepository userRepo;

  @Mock
  private CopilotRecommendationRepository recRepo;

  @Mock
  private MerchantConsentRepository consentRepo;

  @Mock
  private MlModelRegistry missingRegistry;

  private CopilotService copilotService;
  private ConsentService consentService;

  @BeforeEach
  void setUp() {
    consentService = new ConsentService(consentRepo, userRepo, txRepo, recRepo);
    TribuoMlModelRegistry realRegistry = new TribuoMlModelRegistry(
        new DefaultResourceLoader(),
        "classpath:ml/merchant-copilot-models-v1.0.0.bin");
    realRegistry.reload();

    copilotService = new CopilotService(
        txRepo, userRepo, recRepo, consentService,
        new MerchantFeatureExtractor(), realRegistry, new ObjectMapper());
  }

  private MerchantConsent activeConsent() {
    return new MerchantConsent(
        SUB, MerchantConsent.CURRENT_VERSION, true, true, true, LocalDateTime.now());
  }

  private List<Transaction> sampleHighTicketElectronicsLedger() {
    LocalDateTime now = LocalDateTime.now();
    return List.of(
        new Transaction(MID, "PTM-1", "Ramesh Sharma", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("65000.00"), BigDecimal.ZERO, new BigDecimal("65000.00"),
            "SUCCESS", null, "SETTLED", "SET-1", now.minusDays(20), now.minusDays(19)),
        new Transaction(MID, "PTM-2", "priya@okicici", "UPI", "PAYTM_SOUNDBOX_UPI",
            new BigDecimal("52000.00"), BigDecimal.ZERO, new BigDecimal("52000.00"),
            "SUCCESS", null, "SETTLED", "SET-2", now.minusDays(15), now.minusDays(14)),
        new Transaction(MID, "PTM-3", "Anil Gupta", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("4800.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "UPI_LIMIT_EXCEEDED", "NOT_APPLICABLE", null, now.minusDays(4), null),
        new Transaction(MID, "PTM-4", "Karan Patel", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("6200.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "CUSTOMER_CANCELLED", "NOT_APPLICABLE", null, now.minusDays(2), null),
        new Transaction(MID, "PTM-5", "Sneha Rao", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("5400.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "BANK_DECLINED", "NOT_APPLICABLE", null, now.minusDays(1), null)
    );
  }

  @Test
  void failsWith503ExceptionWhenModelArtifactIsMissingOrCorrupt() {
    when(consentRepo.findByOwnerSub(SUB)).thenReturn(Optional.of(activeConsent()));
    when(missingRegistry.isReady()).thenReturn(false);
    when(missingRegistry.getStatus()).thenReturn(MlModelRegistry.RegistryStatus.MISSING);
    when(missingRegistry.getLastError()).thenReturn("Serialized ML model bundle not found");

    CopilotService unavailableCopilot = new CopilotService(
        txRepo, userRepo, recRepo, consentService,
        new MerchantFeatureExtractor(), missingRegistry, new ObjectMapper());

    assertThatThrownBy(() -> unavailableCopilot.analyzeAndRecommend(SUB))
        .isInstanceOf(AiCoreUnavailableException.class)
        .hasMessageContaining("No fallback rules are permitted");
  }

  @Test
  void runsTribuoInferenceAnonymizesPiiAndEnforcesApprovalLifecycle() {
    MerchantUser user = new MerchantUser(
        SUB, "shop@example.com", "Shop Owner", null, "Electronics Shop", "GOOGLE",
        LocalDateTime.now(), LocalDateTime.now());
    user.switchActiveMerchant(MID, "Electronics Shop");

    when(consentRepo.findByOwnerSub(SUB)).thenReturn(Optional.of(activeConsent()));
    when(userRepo.findByGoogleSub(SUB)).thenReturn(Optional.of(user));
    when(txRepo.findByMerchantIdOrderByTransactionTimeDesc(MID)).thenReturn(sampleHighTicketElectronicsLedger());
    when(recRepo.save(any(CopilotRecommendation.class))).thenAnswer(inv -> inv.getArgument(0));

    CopilotRecommendationResponse created = copilotService.analyzeAndRecommend(SUB);

    assertThat(created.eligibleAbove1L()).isTrue();
    assertThat(created.status()).isEqualTo(CopilotRecommendation.STATUS_PENDING);
    assertThat(created.recommendedAction()).isEqualTo("UPI_EMI");
    assertThat(created.mlSegment()).isNotBlank();
    assertThat(created.opportunityType()).isEqualTo("HIGH_TICKET_RETENTION");
    assertThat(created.observedFacts()).isNotEmpty();
    assertThat(created.possibleExplanations()).isNotEmpty();
    assertThat(created.actualMeasuredImpactInr()).isNull();
    assertThat(created.modelUsed()).contains("PaytmMerchantGrowthCopilot-TribuoEnsemble");

    String joinedObserved = String.join(" ", created.observedFacts());
    assertThat(joinedObserved)
        .doesNotContain("Ramesh Sharma")
        .doesNotContain("priya@okicici")
        .doesNotContain("Anil Gupta");

    CopilotRecommendation stored = new CopilotRecommendation(
        MID, SUB, true, new BigDecimal("117000.00"), 2, new BigDecimal("117000.00"),
        5, new BigDecimal("133400.00"), new BigDecimal("351.00"), "HIGH",
        "Explanation", "UPI_EMI", "Enable UPI EMI", "Rationale", "Benefit",
        new BigDecimal("11000.00"), "Compliant", "PaytmMerchantGrowthCopilot-TribuoEnsemble v1.0.0",
        LocalDateTime.now());
    when(recRepo.findByIdAndOwnerSub(10L, SUB)).thenReturn(Optional.of(stored));

    CopilotRecommendationResponse approved = copilotService.approveRecommendation(SUB, 10L);
    assertThat(approved.status()).isEqualTo(CopilotRecommendation.STATUS_APPROVED);
    assertThat(approved.executionOutcome()).contains("Simulated Activation");

    CopilotRecommendationResponse activated = copilotService.activateRecommendation(SUB, 10L);
    assertThat(activated.status()).isEqualTo(CopilotRecommendation.STATUS_ACTIVATED);
  }

  @Test
  void complianceGuardrailRejectsSurchargeAndBillSplittingSuggestions() {
    assertThatThrownBy(() -> ComplianceGuardrail.assertCompliant(
        "UPI_EMI",
        "Large UPI tickets face MDR.",
        "Pass fee to buyers",
        "Charge a surcharge of 1% to customer on orders above 2000.",
        "Saves fees"
    )).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RBI/NPCI");

    assertThatThrownBy(() -> ComplianceGuardrail.assertCompliant(
        "WORKING_CAPITAL_CREDIT",
        "Large bills risk MDR.",
        "Split payments",
        "Ask buyers to split the bill under 2000 into two QR scans.",
        "Avoids MDR"
    )).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RBI/NPCI");
  }
}
