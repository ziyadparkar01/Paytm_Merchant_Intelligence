package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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
  private LlmClient llmClient;

  private CopilotService copilotService;

  @BeforeEach
  void setUp() {
    ConsentService consentService = new ConsentService(consentRepo, userRepo, txRepo, recRepo);
    copilotService = new CopilotService(
        txRepo, userRepo, recRepo, consentService, llmClient, new ObjectMapper());
  }

  private MerchantConsent activeConsent() {
    return new MerchantConsent(
        SUB, MerchantConsent.CURRENT_VERSION, true, true, true, LocalDateTime.now());
  }

  private List<Transaction> sampleMerchantLedger() {
    LocalDateTime now = LocalDateTime.now();
    return List.of(
        new Transaction(MID, "PTM-1", "Ramesh Sharma", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("65000.00"), BigDecimal.ZERO, new BigDecimal("65000.00"),
            "SUCCESS", null, "SETTLED", "SET-1", now.minusDays(2), now.minusDays(1)),
        new Transaction(MID, "PTM-2", "priya@okicici", "UPI", "PAYTM_SOUNDBOX_UPI",
            new BigDecimal("52000.00"), BigDecimal.ZERO, new BigDecimal("52000.00"),
            "SUCCESS", null, "PENDING_SETTLEMENT", null, now.minusDays(1), null),
        new Transaction(MID, "PTM-3", "Anil Gupta", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("4500.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "UPI_LIMIT_EXCEEDED", "NOT_APPLICABLE", null, now, null)
    );
  }

  @Test
  void failsWhenAiCoreIsUnconfiguredProvingAiIsMandatory() {
    when(consentRepo.findByOwnerSub(SUB)).thenReturn(Optional.of(activeConsent()));
    when(llmClient.isConfigured()).thenReturn(false);

    assertThatThrownBy(() -> copilotService.analyzeAndRecommend(SUB))
        .isInstanceOf(AiCoreUnavailableException.class)
        .hasMessageContaining("LLM_API_KEY");
  }

  @Test
  void anonymizesCustomerPiiAndEnforcesMerchantApprovalLifecycle() {
    MerchantUser user = new MerchantUser(
        SUB, "shop@example.com", "Shop Owner", null, "Electronics Shop", "GOOGLE",
        LocalDateTime.now(), LocalDateTime.now());
    user.switchActiveMerchant(MID, "Electronics Shop");

    when(consentRepo.findByOwnerSub(SUB)).thenReturn(Optional.of(activeConsent()));
    when(userRepo.findByGoogleSub(SUB)).thenReturn(Optional.of(user));
    when(txRepo.findByMerchantIdOrderByTransactionTimeDesc(MID)).thenReturn(sampleMerchantLedger());
    when(llmClient.isConfigured()).thenReturn(true);
    when(llmClient.modelIdentifier()).thenReturn("gemini-2.5-flash");
    when(llmClient.generateGroundedAnswer(anyString(), anyString())).thenReturn(Optional.of("""
        {
          "atRiskCount": 3,
          "atRiskVolume": 121500.00,
          "riskLevel": "HIGH",
          "whyExplanation": "Monthly UPI volume exceeds ₹1,00,000 and 3 tickets above ₹2,000 include failed large checkouts.",
          "recommendedAction": "UPI_EMI",
          "actionTitle": "Enable UPI EMI on ₹2,000+ checkouts",
          "actionRationale": "Gives buyers flexible installments digitally without paying cash.",
          "merchantBenefitSummary": "Retains large orders without adding any buyer fee",
          "projectedRetainedMonthlyInr": 110000.00,
          "complianceNotes": "Zero customer surcharge; RBI/NPCI & DPDP compliant."
        }
        """));
    when(recRepo.save(any(CopilotRecommendation.class))).thenAnswer(inv -> inv.getArgument(0));

    CopilotRecommendationResponse created = copilotService.analyzeAndRecommend(SUB);

    assertThat(created.eligibleAbove1L()).isTrue();
    assertThat(created.status()).isEqualTo(CopilotRecommendation.STATUS_PENDING);
    assertThat(created.recommendedAction()).isEqualTo("UPI_EMI");
    assertThat(created.modelUsed()).isEqualTo("gemini-2.5-flash");

    // Verify PII never reaches the LLM prompt
    ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
    verify(llmClient).generateGroundedAnswer(anyString(), promptCaptor.capture());
    assertThat(promptCaptor.getValue())
        .contains("Buyer-01")
        .doesNotContain("Ramesh Sharma")
        .doesNotContain("priya@okicici")
        .doesNotContain("Anil Gupta");

    // Merchant explicitly approves before outcome is produced
    CopilotRecommendation stored = new CopilotRecommendation(
        MID, SUB, true, new BigDecimal("117000.00"), 2, new BigDecimal("117000.00"),
        3, new BigDecimal("121500.00"), new BigDecimal("351.00"), "HIGH",
        "Explanation", "UPI_EMI", "Enable UPI EMI", "Rationale", "Benefit",
        new BigDecimal("110000.00"), "Compliant", "gemini-2.5-flash", LocalDateTime.now());
    when(recRepo.findByIdAndOwnerSub(10L, SUB)).thenReturn(Optional.of(stored));

    CopilotRecommendationResponse approved = copilotService.approveRecommendation(SUB, 10L);
    assertThat(approved.status()).isEqualTo(CopilotRecommendation.STATUS_APPROVED);
    assertThat(approved.executionOutcome()).contains("UPI / Credit EMI enabled");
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
