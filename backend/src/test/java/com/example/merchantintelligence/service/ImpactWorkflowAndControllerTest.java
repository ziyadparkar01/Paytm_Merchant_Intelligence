package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.RecommendationBaselineSnapshotRepository;
import com.example.merchantintelligence.repository.RecommendationImpactMeasurementRepository;
import com.example.merchantintelligence.repository.RecommendationInterventionRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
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
class ImpactWorkflowAndControllerTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtSessionService jwtSessionService;
  @Autowired private MerchantUserRepository userRepository;
  @Autowired private RecommendationBaselineSnapshotRepository baselineRepository;
  @Autowired private RecommendationInterventionRepository interventionRepository;
  @Autowired private RecommendationImpactMeasurementRepository measurementRepository;

  private String createAuthedUser(String sub, String email, String mid, boolean grantConsent) throws Exception {
    MerchantUser user = userRepository.findByGoogleSub(sub).orElseGet(() -> {
      MerchantUser u = new MerchantUser(
          sub, email, "Phase 3 Merchant", null, "Phase 3 Store", "GOOGLE",
          LocalDateTime.now(), LocalDateTime.now());
      u.switchActiveMerchant(mid, "Phase 3 Store");
      return userRepository.save(u);
    });
    String auth = "Bearer " + jwtSessionService.issueToken(user);
    if (grantConsent) {
      mockMvc.perform(post("/api/consent")
              .header("Authorization", auth)
              .contentType(MediaType.APPLICATION_JSON)
              .content("""
                  {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                  """))
          .andExpect(status().isOk());
    }
    return auth;
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void panelFollowUpMeasuresOnlyTheNewBatchAfterDecemberActivation() throws Exception {
    String owner = "panel-follow-up";
    String auth = createAuthedUser(owner, "panel@example.invalid", "USER_panel_followup", true);
    userRepository.findByGoogleSub(owner).orElseThrow().switchActiveMerchant("USER_panel_followup", "Electronics Demo");
    Path files = Path.of("../output/downloads");
    var before = new MockMultipartFile("file", "before.csv", "text/csv",
        Files.readAllBytes(files.resolve("Paytm_Merchant_Intelligence_Panel_Demo.csv")));
    mockMvc.perform(multipart("/api/transactions/import").file(before).header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.insertedCount").value(72));
    var result = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn();
    long id = objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asLong();
    String base = "/api/copilot/recommendations/" + id;
    for (String step : new String[]{"/approve", "/activate", "/complete"}) {
      mockMvc.perform(post(base + step).header("Authorization", auth)).andExpect(status().isOk());
    }
    // Reproduce the reported activation independently of the machine running this test.
    var intervention = interventionRepository.findByRecommendationIdAndOwnerSub(id, owner).orElseThrow();
    intervention.markActivated(LocalDateTime.parse("2026-12-18T20:52:13.973615"), "Simulation");
    intervention.markCompleted(LocalDateTime.parse("2026-12-18T20:52:18"), "Completed");
    interventionRepository.save(intervention);
    var historical = new MockMultipartFile("file", "historical.csv", "text/csv",
        Files.readAllBytes(Path.of("src/test/resources/fixtures/interventions/improvement_after.csv")));
    mockMvc.perform(multipart(base + "/impact/upload").file(historical).header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.insertedCount").value(30));
    mockMvc.perform(post(base + "/impact/measure").header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.comparability.status").value("INVALID_COMPARISON"))
        .andExpect(jsonPath("$.metrics").isEmpty());

    assertPanelDashboard(auth);
    assertThat(panelPdf(auth, "invalid"))
        .contains("INVALID_COMPARISON", "Post-intervention ledger ends on or before")
        .doesNotContain("102 txns", "434,265.00");

    var after = new MockMultipartFile("file", "after.csv", "text/csv",
        Files.readAllBytes(files.resolve("Paytm_Merchant_Intelligence_Post_Intervention_Demo.csv")));
    var upload = mockMvc.perform(multipart(base + "/impact/upload").file(after).header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.insertedCount").value(72))
        .andExpect(jsonPath("$.rejectedCount").value(0)).andReturn();
    String batch = objectMapper.readTree(upload.getResponse().getContentAsString()).get("batchId").asText();
    assertThat(panelPdf(auth, "pending")).contains(batch, "Select Measure Before/After Impact")
        .doesNotContain("INVALID_COMPARISON");
    mockMvc.perform(post(base + "/impact/measure").param("batchId", batch).header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.comparability.status").value("VALID"))
        .andExpect(jsonPath("$.baseline.transactionCount").value(72))
        .andExpect(jsonPath("$.intervention.postBatchId").value(batch))
        .andExpect(jsonPath("$.interpretation.overallHeadline").value(org.hamcrest.Matchers.startsWith("Synthetic simulation")))
        .andExpect(jsonPath("$.metrics").isNotEmpty());
    assertPanelDashboard(auth);
    assertThat(panelPdf(auth, "measured"))
        .contains(batch, "Comparability Status VALID", "Synthetic simulation only",
            "INR 398,033.00", "91.67%", "INR 10,694.00",
            "30-day equivalent", "Prior-volume baseline", "The baseline was closer on this batch.")
        .doesNotContain("INVALID_COMPARISON", "INSUFFICIENT_DATA");
  }

  private void assertPanelDashboard(String auth) throws Exception {
    mockMvc.perform(get("/api/dashboard").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalTransactions").value(72))
        .andExpect(jsonPath("$.successfulTransactions").value(60))
        .andExpect(jsonPath("$.failedTransactions").value(12))
        .andExpect(jsonPath("$.totalTransactionValue").value(348374.0))
        .andExpect(jsonPath("$.successRate").value(83.3));
    mockMvc.perform(get("/api/reconciliation").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.summary.pendingSettlementCount").value(2))
        .andExpect(jsonPath("$.summary.pendingSettlementAmount").value(7999.0));
    mockMvc.perform(get("/api/copilot/payment-mix").header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.paytmPaymentSharePct").value(43.18))
        .andExpect(jsonPath("$.captureHold.synthetic").value(true))
        .andExpect(jsonPath("$.captureHold.failedCount").value(12))
        .andExpect(jsonPath("$.captureHold.failedAmountInr").value(108567.0))
        .andExpect(jsonPath("$.captureHold.capture.count").value(7))
        .andExpect(jsonPath("$.captureHold.capture.amountInr").value(64874.0))
        .andExpect(jsonPath("$.captureHold.capture.bankTimeouts").value(4))
        .andExpect(jsonPath("$.captureHold.hold.upiLimits").value(1))
        .andExpect(jsonPath("$.captureHold.hold.flowCounts.QR").value(5))
        .andExpect(jsonPath("$.captureHold.hold.amountInr").value(43693.0))
        .andExpect(jsonPath("$.captureHold.unclassified.count").value(0));
    mockMvc.perform(get("/api/copilot/weekly-summary").header("Authorization", auth))
        .andExpect(status().isOk()).andExpect(jsonPath("$.paymentMix.paytmSharePct").value(43.18));
  }

  private String panelPdf(String auth, String stage) throws Exception {
    byte[] bytes = mockMvc.perform(get("/api/copilot/report/export").header("Authorization", auth))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    String destination = System.getProperty("panel.impact.report.dir");
    if (destination != null) {
      Files.write(Files.createDirectories(Path.of(destination)).resolve(stage + ".pdf"), bytes);
    }
    try (var doc = Loader.loadPDF(bytes)) {
      String text = new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
      assertThat(text).contains("SYNTHETIC DEMONSTRATION DATA", "72 txns", "83.3% success", "16.7% failure", "60 success, 12 failed",
          "INR 348,374.00", "INR 456,941.00", "12 failed / 54 attempts", "INR 7,999.00", "2 pending",
          "Paytm share of classified value 43.2%", "INR 108,567.00", "INR 70,568.55", "Scenario assumes 65%")
          .contains("Capture / other providers 7 INR 64,874.00 4 3", "Hold / Paytm 5 INR 43,693.00 4 1")
          .doesNotContain("Confidence 100.0%", "80% band:", "PANEL-SYN-", "SIM-POST-");
      return text;
    }
  }

  @Test
  void enforcesEndToEndPhase3BaselineUploadMeasureHistoryAndSecurity() throws Exception {
    String auth = createAuthedUser("P3-OWNER-SUB", "p3owner@merchant.local", "USER_p3_owner", true);
    String otherAuth = createAuthedUser("P3-OTHER-SUB", "p3other@merchant.local", "USER_p3_other", true);
    String noConsentAuth = createAuthedUser("P3-NOCONSENT-SUB", "p3nc@merchant.local", "USER_p3_nc", false);

    // 1. Upload baseline ledger (10 days, 10 txns, past dates so post-intervention dates follow activation)
    MockMultipartFile baselineCsv = new MockMultipartFile(
        "file", "baseline.csv", "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,failure_reason,transaction_time
        P3B-1,Ramesh Sharma,UPI,PAYTM_UPI_QR,3200.00,SUCCESS,,2026-01-01T10:00:00
        P3B-2,priya@okicici,UPI,PAYTM_UPI_QR,4100.00,FAILED,UPI_LIMIT_EXCEEDED,2026-01-02T11:00:00
        P3B-3,Buyer-3,UPI,PAYTM_UPI_QR,2800.00,SUCCESS,,2026-01-03T12:00:00
        P3B-4,Buyer-4,CARD,CREDIT_CARD,2500.00,SUCCESS,,2026-01-04T13:00:00
        P3B-5,Buyer-5,UPI,PAYTM_UPI_QR,3900.00,FAILED,GATEWAY_DECLINED,2026-01-05T14:00:00
        P3B-6,Buyer-6,UPI,PAYTM_UPI_QR,1200.00,SUCCESS,,2026-01-06T15:00:00
        P3B-7,Buyer-7,UPI,PAYTM_UPI_QR,1500.00,SUCCESS,,2026-01-07T16:00:00
        P3B-8,Buyer-8,UPI,PAYTM_UPI_QR,1800.00,SUCCESS,,2026-01-08T17:00:00
        P3B-9,Buyer-9,UPI,PAYTM_UPI_QR,2200.00,SUCCESS,,2026-01-09T18:00:00
        P3B-10,Buyer-10,UPI,PAYTM_UPI_QR,2400.00,SUCCESS,,2026-01-10T19:00:00
        """.getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import").file(baselineCsv).header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(10));

    // 2. Analyze recommendation -> PENDING_APPROVAL (no post upload allowed yet)
    MvcResult analyzeRes = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    long recId = objectMapper.readTree(analyzeRes.getResponse().getContentAsString()).get("id").asLong();

    MockMultipartFile postCsv = new MockMultipartFile(
        "file", "post_intervention.csv", "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,failure_reason,transaction_time
        P3P-1,Secret Customer,UPI,PAYTM_UPI_QR,3500.00,SUCCESS,,2030-01-01T10:00:00
        P3P-2,secret@okicici,UPI,PAYTM_UPI_QR,4200.00,SUCCESS,,2030-01-02T11:00:00
        P3P-3,Buyer-P3,UPI,PAYTM_UPI_QR,3100.00,SUCCESS,,2030-01-03T12:00:00
        P3P-4,Buyer-P4,UPI,PAYTM_UPI_QR,2600.00,SUCCESS,,2030-01-04T13:00:00
        P3P-5,Buyer-P5,UPI,PAYTM_UPI_QR,2900.00,SUCCESS,,2030-01-05T14:00:00
        P3P-6,Buyer-P6,UPI,PAYTM_UPI_QR,1900.00,SUCCESS,,2030-01-06T15:00:00
        P3P-7,Buyer-P7,UPI,PAYTM_UPI_QR,2100.00,SUCCESS,,2030-01-07T16:00:00
        P3P-8,Buyer-P8,UPI,PAYTM_UPI_QR,2700.00,SUCCESS,,2030-01-08T17:00:00
        P3P-9,Buyer-P9,UPI,PAYTM_UPI_QR,3000.00,SUCCESS,,2030-01-09T18:00:00
        P3P-10,Buyer-P10,UPI,PAYTM_UPI_QR,3300.00,SUCCESS,,2030-01-10T19:00:00
        """.getBytes(StandardCharsets.UTF_8));

    // Unapproved recommendation cannot accept post upload
    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(postCsv).header("Authorization", auth))
        .andExpect(status().isBadRequest());

    // 3. Approve -> captures immutable baseline snapshot
    mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/approve").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_APPROVED));

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/baseline").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.available").value(true))
        .andExpect(jsonPath("$.transactionCount").value(10))
        .andExpect(jsonPath("$.successRatePct").value(80.0));

    // 4. Activate -> intervention becomes ACTIVATED
    mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/activate").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value(CopilotRecommendation.STATUS_ACTIVATED));

    // 5. Reject non-CSV, USD currency mismatch, and unauthenticated/cross-merchant access
    MockMultipartFile pdfFile = new MockMultipartFile("file", "bad.pdf", "application/pdf", "pdf".getBytes());
    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(pdfFile).header("Authorization", auth))
        .andExpect(status().isBadRequest());

    MockMultipartFile usdCsv = new MockMultipartFile(
        "file", "usd.csv", "text/csv",
        "reference_id,amount,currency,status,transaction_time\nU1,100,USD,SUCCESS,2030-01-01T10:00:00\n".getBytes());
    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(usdCsv).header("Authorization", auth))
        .andExpect(status().isBadRequest());

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/baseline"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/baseline").header("Authorization", noConsentAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/baseline").header("Authorization", otherAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(postCsv).header("Authorization", otherAuth))
        .andExpect(status().isForbidden());

    // 6. Upload valid post-intervention CSV & reject duplicate batch upload
    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(postCsv).header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(10))
        .andExpect(jsonPath("$.currency").value("INR"));

    mockMvc.perform(multipart("/api/copilot/recommendations/" + recId + "/impact/upload")
            .file(postCsv).header("Authorization", auth))
        .andExpect(status().isBadRequest());

    // 7. Measure before/after impact, verify zero PII, verify baseline immutability & history
    MvcResult measureRes = mockMvc.perform(post("/api/copilot/recommendations/" + recId + "/impact/measure")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comparability.status").value("VALID"))
        .andExpect(jsonPath("$.calculationVersion").value("5.0.0"))
        .andExpect(jsonPath("$.interpretation.overallHeadline").exists())
        .andReturn();

    String body = measureRes.getResponse().getContentAsString();
    assertThat(body).doesNotContain("Secret Customer").doesNotContain("secret@okicici")
        .doesNotContain("Ramesh Sharma").doesNotContain("priya@okicici");

    JsonNode root = objectMapper.readTree(body);
    assertThat(root.get("baseline").get("transactionCount").asLong()).isEqualTo(10L);
    assertThat(root.get("baseline").get("successRatePct").asDouble()).isEqualTo(80.0);

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/impact").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comparability.status").value("VALID"));

    mockMvc.perform(get("/api/copilot/impact/history").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1));

    // 8. Rejected recommendation cannot accept baseline or post upload
    MvcResult secondRes = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    long rejectedId = objectMapper.readTree(secondRes.getResponse().getContentAsString()).get("id").asLong();
    mockMvc.perform(post("/api/copilot/recommendations/" + rejectedId + "/reject").header("Authorization", auth))
        .andExpect(status().isOk());
    assertThat(baselineRepository.existsByRecommendationId(rejectedId)).isFalse();
    mockMvc.perform(multipart("/api/copilot/recommendations/" + rejectedId + "/impact/upload")
            .file(postCsv).header("Authorization", auth))
        .andExpect(status().isBadRequest());

    // 9. DPDP withdrawal erases Phase 3 records cleanly
    mockMvc.perform(delete("/api/consent").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revoked").value(true));
    assertThat(baselineRepository.findByRecommendationIdAndOwnerSub(recId, "P3-OWNER-SUB")).isEmpty();
    assertThat(interventionRepository.findByRecommendationIdAndOwnerSub(recId, "P3-OWNER-SUB")).isEmpty();
    assertThat(measurementRepository.findByMerchantIdAndOwnerSubOrderByMeasuredAtDesc("USER_p3_owner", "P3-OWNER-SUB")).isEmpty();
  }
}
