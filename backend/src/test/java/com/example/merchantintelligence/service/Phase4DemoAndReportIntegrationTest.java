package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
class Phase4DemoAndReportIntegrationTest {

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtSessionService jwtSessionService;
  @Autowired private MerchantUserRepository userRepository;
  @Autowired private SyntheticDemoScenarioService scenarioService;

  private String createAuthedUser(String sub, String email, String mid) throws Exception {
    MerchantUser user = userRepository.findByGoogleSub(sub).orElseGet(() -> {
      MerchantUser u = new MerchantUser(
          sub, email, "Demo Owner", null, "Demo Store", "GOOGLE",
          LocalDateTime.now(), LocalDateTime.now());
      u.switchActiveMerchant(mid, "Demo Store");
      return userRepository.save(u);
    });
    String auth = "Bearer " + jwtSessionService.issueToken(user);
    mockMvc.perform(post("/api/consent")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());
    return auth;
  }

  @Test
  void deterministicGeneratorProducesReproducibleDistinctMerchantProfiles() {
    LocalDateTime anchor = LocalDateTime.of(2026, 11, 20, 18, 0);
    var scenarios = scenarioService.listScenarios();
    assertThat(scenarios).hasSize(5);

    Set<String> allRefIds = new HashSet<>();
    for (var s : scenarios) {
      String mid = SyntheticDemoScenarioService.scenarioMerchantId("SUB-DET", s.key());
      List<Transaction> run1 = scenarioService.generateBaselineTransactions(mid, s.key(), anchor);
      List<Transaction> run2 = scenarioService.generateBaselineTransactions(mid, s.key(), anchor);

      assertThat(run1).hasSizeGreaterThanOrEqualTo(40);
      assertThat(run1).hasSameSizeAs(run2);
      for (int i = 0; i < run1.size(); i++) {
        assertThat(run1.get(i).getReferenceId()).isEqualTo(run2.get(i).getReferenceId());
        assertThat(run1.get(i).getAmount()).isEqualByComparingTo(run2.get(i).getAmount());
        assertThat(allRefIds.add(run1.get(i).getReferenceId())).isTrue();
      }
    }
  }

  @Test
  void runsCompleteEndToEndDemoAcceptanceAcrossScenariosAlertsAndPdfReport() throws Exception {
    String auth = createAuthedUser("P4-DEMO-SUB", "p4demo@merchant.local", "USER_p4_init");
    String otherAuth = createAuthedUser("P4-OTHER-SUB", "p4other@merchant.local", "USER_p4_other");

    // 1. Healthy merchant: loads cleanly, alerts report NO_ACTION_REQUIRED
    mockMvc.perform(post("/api/demo/scenarios/HEALTHY_MERCHANT/load").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedTransactions").value(45))
        .andExpect(jsonPath("$.dataLabel").value("SYNTHETIC_DEMONSTRATION_DATA"));

    mockMvc.perform(get("/api/copilot/alerts").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].alertKey").value("NO_ACTION_REQUIRED"));

    // 2. Payment Failure merchant: full journey -> analyze -> approve -> activate -> upload post CSV -> measure
    mockMvc.perform(post("/api/demo/scenarios/PAYMENT_FAILURE_MERCHANT/load").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedTransactions").value(48));

    mockMvc.perform(get("/api/copilot/alerts").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].alertKey").value("FAILURE_RATE_SPIKE"));

    MvcResult failAnalyze = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    long failRecId = objectMapper.readTree(failAnalyze.getResponse().getContentAsString()).get("id").asLong();

    mockMvc.perform(post("/api/copilot/recommendations/" + failRecId + "/approve").header("Authorization", auth))
        .andExpect(status().isOk());
    mockMvc.perform(post("/api/copilot/recommendations/" + failRecId + "/activate").header("Authorization", auth))
        .andExpect(status().isOk());

    MvcResult postCsvRes = mockMvc.perform(get("/api/demo/scenarios/PAYMENT_FAILURE_MERCHANT/post-csv")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    MockMultipartFile postFile = new MockMultipartFile(
        "file", "demo-post-payment_failure_merchant.csv", "text/csv",
        postCsvRes.getResponse().getContentAsByteArray());

    mockMvc.perform(multipart("/api/copilot/recommendations/" + failRecId + "/impact/upload")
            .file(postFile).header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(24));

    mockMvc.perform(post("/api/copilot/recommendations/" + failRecId + "/impact/measure")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.baseline.transactionCount").value(48))
        .andExpect(jsonPath("$.comparability.status").value("LIMITED_COMPARABILITY"))
        .andExpect(jsonPath("$.interpretation.improvements").isNotEmpty());

    // Cross-merchant isolation: other user cannot access failRecId report/impact
    mockMvc.perform(get("/api/copilot/recommendations/" + failRecId + "/impact").header("Authorization", otherAuth))
        .andExpect(status().isForbidden());

    // 3. Export PDF Report and verify %PDF header
    MvcResult pdfRes = mockMvc.perform(get("/api/copilot/report/export").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.APPLICATION_PDF))
        .andReturn();
    byte[] pdfBytes = pdfRes.getResponse().getContentAsByteArray();
    assertThat(pdfBytes.length).isGreaterThan(500);
    assertThat(new String(pdfBytes, 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");

    // 4. Settlement Delay merchant: unfavourable / limited post CSV outcome
    mockMvc.perform(post("/api/demo/scenarios/SETTLEMENT_DELAY_MERCHANT/load").header("Authorization", auth))
        .andExpect(status().isOk());
    MvcResult setlAnalyze = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    long setlRecId = objectMapper.readTree(setlAnalyze.getResponse().getContentAsString()).get("id").asLong();
    mockMvc.perform(post("/api/copilot/recommendations/" + setlRecId + "/approve").header("Authorization", auth))
        .andExpect(status().isOk());
    mockMvc.perform(post("/api/copilot/recommendations/" + setlRecId + "/activate").header("Authorization", auth))
        .andExpect(status().isOk());

    MvcResult setlPostRes = mockMvc.perform(get("/api/demo/scenarios/SETTLEMENT_DELAY_MERCHANT/post-csv")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    MockMultipartFile setlPostFile = new MockMultipartFile(
        "file", "demo-post-settlement_delay.csv", "text/csv",
        setlPostRes.getResponse().getContentAsByteArray());
    mockMvc.perform(multipart("/api/copilot/recommendations/" + setlRecId + "/impact/upload")
            .file(setlPostFile).header("Authorization", auth))
        .andExpect(status().isOk());
    MvcResult setlMeasure = mockMvc.perform(post("/api/copilot/recommendations/" + setlRecId + "/impact/measure")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comparability.status").value("LIMITED_COMPARABILITY"))
        .andReturn();
    JsonNode setlJson = objectMapper.readTree(setlMeasure.getResponse().getContentAsString());
    assertThat(setlJson.get("interpretation").get("deteriorations").size()).isGreaterThan(0);

    // 5. High-Ticket Risk merchant: insufficient post data (<5 txns)
    mockMvc.perform(post("/api/demo/scenarios/HIGH_TICKET_RISK_MERCHANT/load").header("Authorization", auth))
        .andExpect(status().isOk());
    MvcResult htAnalyze = mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    long htRecId = objectMapper.readTree(htAnalyze.getResponse().getContentAsString()).get("id").asLong();
    mockMvc.perform(post("/api/copilot/recommendations/" + htRecId + "/approve").header("Authorization", auth))
        .andExpect(status().isOk());
    mockMvc.perform(post("/api/copilot/recommendations/" + htRecId + "/activate").header("Authorization", auth))
        .andExpect(status().isOk());
    MvcResult htPostRes = mockMvc.perform(get("/api/demo/scenarios/HIGH_TICKET_RISK_MERCHANT/post-csv")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andReturn();
    MockMultipartFile htPostFile = new MockMultipartFile(
        "file", "demo-post-highticket.csv", "text/csv",
        htPostRes.getResponse().getContentAsByteArray());
    mockMvc.perform(multipart("/api/copilot/recommendations/" + htRecId + "/impact/upload")
            .file(htPostFile).header("Authorization", auth))
        .andExpect(status().isOk());
    mockMvc.perform(post("/api/copilot/recommendations/" + htRecId + "/impact/measure")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.comparability.status").value("INSUFFICIENT_DATA"));

    // 6. UPI Opportunity merchant loads and analyzes cleanly
    mockMvc.perform(post("/api/demo/scenarios/UPI_OPPORTUNITY_MERCHANT/load").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedTransactions").value(50));
    mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recommendationCategory").value("UPI_GROWTH_ENGAGEMENT"));
  }
}
