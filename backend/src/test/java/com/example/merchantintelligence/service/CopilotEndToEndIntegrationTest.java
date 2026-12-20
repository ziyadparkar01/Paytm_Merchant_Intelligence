package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import com.example.merchantintelligence.security.SecretCryptoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CopilotEndToEndIntegrationTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private JwtSessionService jwtSessionService;

  @Autowired
  private MerchantUserRepository userRepository;

  @Autowired
  private CopilotRecommendationRepository recRepository;

  @Autowired
  private RecommendationEvidenceRepository evidenceRepository;

  @Autowired
  private LifecycleAuditRepository auditRepository;

  @Test
  void rejectsUrlQueryTokenAuthAndRequiresIndependentEncryptionKey() {
    assertThatThrownBy(() -> new SecretCryptoService(""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("app.gateway.encryption-key");

    SecretCryptoService validCrypto = new SecretCryptoService("separate-aes-key-not-jwt-secret-2026");
    String encrypted = validCrypto.encrypt("rzp_secret_value");
    assertThat(validCrypto.decrypt(encrypted)).isEqualTo("rzp_secret_value");
  }

  @Test
  void enforcesQueryTokenRejectionConsentIsolationPartialCsvErrorsAndFullApprovalFlow() throws Exception {
    MerchantUser freshUser = userRepository.findByGoogleSub("E2E-FRESH-SUB")
        .orElseGet(() -> {
          MerchantUser u = new MerchantUser(
              "E2E-FRESH-SUB", "e2e@merchant.local", "E2E Merchant", null,
              "E2E Electronics", "GOOGLE", LocalDateTime.now(), LocalDateTime.now());
          u.switchActiveMerchant("USER_e2e_fresh", "E2E Electronics");
          return userRepository.save(u);
        });
    String demoToken = jwtSessionService.issueToken(freshUser);
    String demoAuth = "Bearer " + demoToken;

    // 1. ?token= query parameter authentication is rejected cleanly (must use Authorization header)
    mockMvc.perform(get("/api/payments/stream").queryParam("token", demoToken))
        .andExpect(status().isUnauthorized());

    // 2. DPDP consent required before CSV import or Copilot analysis (expect 403 Forbidden)
    MockMultipartFile sampleCsv = new MockMultipartFile(
        "file",
        "merchant_partial_bad.csv",
        "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,failure_reason,transaction_time
        E2E-1,Buyer-01,UPI,PAYTM_UPI_QR,4200.00,SUCCESS,,2026-12-01T11:00:00
        E2E-2,Buyer-02,UPI,PAYTM_UPI_QR,INVALID_AMT,SUCCESS,,2026-12-02T11:00:00
        E2E-3,Buyer-03,UPI,PAYTM_UPI_QR,3900.00,FAILED,UPI_LIMIT_EXCEEDED,2026-12-10T14:00:00
        """.getBytes(StandardCharsets.UTF_8));

    mockMvc.perform(multipart("/api/transactions/import").file(sampleCsv).header("Authorization", demoAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(post("/api/copilot/analyze").header("Authorization", demoAuth))
        .andExpect(status().isForbidden());

    // 3. Grant consent
    mockMvc.perform(post("/api/consent")
            .header("Authorization", demoAuth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(true));

    // 4. Malformed CSV missing amount column returns clear 400 error
    MockMultipartFile missingAmountCsv = new MockMultipartFile(
        "file", "bad_header.csv", "text/csv",
        "reference_id,status\nR1,SUCCESS\n".getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import").file(missingAmountCsv).header("Authorization", demoAuth))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("amount column")));

    // 5. Partially invalid CSV imports valid rows cleanly & reports rejectedCount + rowErrors
    mockMvc.perform(multipart("/api/transactions/import").file(sampleCsv).header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(2))
        .andExpect(jsonPath("$.rejectedCount").value(1))
        .andExpect(jsonPath("$.rowErrors[0]").value(org.hamcrest.Matchers.containsString("Row 3")))
        .andExpect(jsonPath("$.normalizedSource").value("PAYTM_MERCHANT_CSV"));

    // Verify legacy recommendation rows with NULL ML fields deserialize cleanly without HTTP 500
    CopilotRecommendation legacyRow = new CopilotRecommendation(
        "USER_e2e_fresh", "E2E-FRESH-SUB", true,
        new java.math.BigDecimal("120000.00"), 3, new java.math.BigDecimal("15000.00"),
        3, new java.math.BigDecimal("15000.00"), new java.math.BigDecimal("45.00"), "HIGH",
        "Legacy explanation", "UPI_EMI", "Legacy action", "Legacy rationale", "Legacy benefit",
        new java.math.BigDecimal("10000.00"), "Compliant", "legacy-model", LocalDateTime.now());
    recRepository.save(legacyRow);
    mockMvc.perform(get("/api/copilot/recommendations").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].anomalyDetected").value(false))
        .andExpect(jsonPath("$[0].anomalyScore").value(0.0));

    // 6. Run Java ML Copilot analysis & inspect recommendation transparency
    MvcResult analyzeRes = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_PENDING))
        .andExpect(jsonPath("$.observedFacts").isArray())
        .andExpect(jsonPath("$.possibleExplanations").isArray())
        .andExpect(jsonPath("$.topFeatures").isMap())
        .andReturn();
    long recId = objectMapper.readTree(analyzeRes.getResponse().getContentAsString()).get("id").asLong();

    // 7. Workspace isolation: another merchant cannot view or approve this user's recommendation
    MerchantUser otherUser = userRepository.findByGoogleSub("ISOLATION-OTHER-SUB")
        .orElseGet(() -> {
          MerchantUser u = new MerchantUser(
              "ISOLATION-OTHER-SUB", "other@merchant.local", "Other Merchant", null,
              "Other Store", "GOOGLE", LocalDateTime.now(), LocalDateTime.now());
          u.switchActiveMerchant("USER_e2e_other", "Other Store");
          return userRepository.save(u);
        });
    String otherToken = jwtSessionService.issueToken(otherUser);
    String otherAuth = "Bearer " + otherToken;

    mockMvc.perform(get("/api/copilot/recommendations/" + recId).header("Authorization", otherAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/approve").header("Authorization", otherAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations").header("Authorization", otherAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));

    // 8. Model-info exposes honest synthetic split metrics & disclaimer
    mockMvc.perform(get("/api/copilot/model-info").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ready").value(true))
        .andExpect(jsonPath("$.manifest.datasetOrigin").value("SYNTHETIC_CHRONO_LEDGER_V2"))
        .andExpect(jsonPath("$.manifest.testSampleCount").value(128))
        .andExpect(jsonPath("$.forecastBenchmark.model.maeInr").value(16377.30))
        .andExpect(jsonPath("$.forecastBenchmark.priorVolume.maeInr").value(13347.07))
        .andExpect(jsonPath("$.forecastBenchmark.priorCloserCount").value(76))
        .andExpect(jsonPath("$.forecastBenchmark.modelCloserCount").value(52));

    // 8. Approve -> upload post-approval batch -> Simulated Activation measures actual impact cleanly
    mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/approve").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_APPROVED));

    MockMultipartFile postBatch = new MockMultipartFile(
        "file", "post_approval.csv", "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,transaction_time
        E2E-POST-1,Buyer-90,UPI,PAYTM_UPI_QR,4500.00,SUCCESS,2030-01-01T12:00:00
        """.getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import").file(postBatch).header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(1));

    mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/activate").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_COMPLETED))
        .andExpect(jsonPath("$.actualMeasuredImpactInr").value(4500.0));

    // 9. Second recommendation can be declined cleanly
    MvcResult secondRes = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andReturn();
    long recId2 = objectMapper.readTree(secondRes.getResponse().getContentAsString()).get("id").asLong();

    mockMvc.perform(post("/api/copilot/recommendations/" + recId2 + "/reject").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_REJECTED));

    // 10. Clean up consent + workspace data at end (1 legacy + 2 analyzed recommendations = 3)
    mockMvc.perform(delete("/api/consent").header("Authorization", demoAuth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revoked").value(true))
        .andExpect(jsonPath("$.deletedTransactions").value(3))
        .andExpect(jsonPath("$.deletedRecommendations").value(3));
  }

  @Test
  void phase2InsightsAreConsentGatedOwnerScopedAndErasedWithConsent() throws Exception {
    String sub = "PHASE2-INSIGHTS-SUB";
    String mid = "USER_phase2_insights";
    String email = "phase2@merchant.local";
    MerchantUser user = userRepository.findByGoogleSub(sub)
        .orElseGet(() -> {
          MerchantUser u = new MerchantUser(
              sub, email, "Phase 2 Merchant", null, "Phase 2 Electronics", "GOOGLE",
              LocalDateTime.now(), LocalDateTime.now());
          u.switchActiveMerchant(mid, "Phase 2 Electronics");
          return userRepository.save(u);
        });
    String auth = "Bearer " + jwtSessionService.issueToken(user);

    // Consent gate: all new read APIs are forbidden before DPDP consent.
    mockMvc.perform(get("/api/copilot/insights/data-quality").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/999999/comparison").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/999999/evidence").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/999999/audit").header("Authorization", auth))
        .andExpect(status().isForbidden());

    mockMvc.perform(post("/api/consent")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());

    MockMultipartFile csv = new MockMultipartFile(
        "file", "phase2_ledger.csv", "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,transaction_time
        P2-1,Buyer-01,UPI,PAYTM_UPI_QR,4500.00,SUCCESS,2026-11-01T11:00:00
        P2-2,Buyer-02,UPI,PAYTM_UPI_QR,8800.00,FAILED,UPI_LIMIT_EXCEEDED,2026-11-02T14:00:00
        P2-3,Buyer-03,UPI,PAYTM_UPI_QR,1200.00,SUCCESS,2026-11-03T11:00:00
        P2-4,Buyer-04,UPI,PAYTM_UPI_QR,6200.00,SUCCESS,2026-11-04T11:00:00
        """.getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import").file(csv).header("Authorization", auth))
        .andExpect(status().isOk());

    MvcResult analyzed = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    com.fasterxml.jackson.databind.JsonNode body =
        objectMapper.readTree(analyzed.getResponse().getContentAsString());
    long recId = body.get("id").asLong();
    assertThat(body.get("supportingEvidence").asText()).isNotBlank();

    // All four new endpoints return 200 with consent.
    mockMvc.perform(get("/api/copilot/insights/data-quality").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.thresholds").isMap())
        .andExpect(jsonPath("$.analysisAllowed").exists());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alternatives").isArray());
    MvcResult evidenceRes = mockMvc.perform(
            get("/api/copilot/recommendations/" + recId + "/evidence").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.evidenceItems").isArray())
        .andExpect(jsonPath("$.immutableSnapshotJson").exists())
        .andReturn();
    assertThat(objectMapper.readTree(evidenceRes.getResponse().getContentAsString())
        .get("immutableSnapshotJson").asText()).isNotBlank();
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].toStatus").value(CopilotRecommendation.STATUS_PENDING))
        .andExpect(jsonPath("$[0].actor").value(email));

    java.util.List<LifecycleAudit> audits =
        auditRepository.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(recId, sub);
    assertThat(audits).isNotEmpty();
    assertThat(audits.get(0).getActor()).isEqualTo(email);
    assertThat(audits.get(0).getModelVersion()).isNotNull();
    assertThat(evidenceRepository.findByRecommendationIdAndOwnerSub(recId, sub)).isPresent();

    // Withdrawing consent erases evidence + audit projections and re-locks the read APIs.
    mockMvc.perform(delete("/api/consent").header("Authorization", auth))
        .andExpect(status().isOk());
    assertThat(evidenceRepository.findByRecommendationIdAndOwnerSub(recId, sub)).isEmpty();
    assertThat(auditRepository.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(recId, sub)).isEmpty();

    mockMvc.perform(get("/api/copilot/insights/data-quality").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/evidence").header("Authorization", auth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit").header("Authorization", auth))
        .andExpect(status().isForbidden());
  }
}
