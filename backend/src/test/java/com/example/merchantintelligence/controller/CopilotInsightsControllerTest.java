package com.example.merchantintelligence.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CopilotInsightsControllerTest {

  private static final String SUB = "INSIGHTS-CONTROLLER-SUB";
  private static final String MID = "USER_insights_controller";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private MerchantUserRepository userRepository;

  @Autowired
  private CopilotRecommendationRepository recRepository;

  @Autowired
  private JwtSessionService jwtSessionService;

  private String auth;
  private Long recId;

  private MerchantUser user(String sub, String email, String mid) {
    return userRepository.findByGoogleSub(sub).orElseGet(() -> {
      MerchantUser u = new MerchantUser(
          sub, email, "Insights Merchant", null, "Insights Store", "GOOGLE",
          LocalDateTime.now(), LocalDateTime.now());
      u.switchActiveMerchant(mid, "Insights Store");
      return userRepository.save(u);
    });
  }

  @BeforeEach
  void setUp() throws Exception {
    MerchantUser owner = user(SUB, "insights-controller@test.local", MID);
    auth = "Bearer " + jwtSessionService.issueToken(owner);

    mockMvc.perform(post("/api/consent")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());

    // A pre-Phase-2 row with no evidence/comparison/audit JSON at all.
    CopilotRecommendation legacy = new CopilotRecommendation(
        MID, SUB, true, new BigDecimal("120000.00"), 2, new BigDecimal("120000.00"),
        2, new BigDecimal("9000.00"), new BigDecimal("360.00"), "HIGH",
        "Legacy explanation", "UPI_EMI", "Legacy action", "Legacy rationale", "Legacy benefit",
        new BigDecimal("9000.00"), "Compliant", "legacy-model", LocalDateTime.now());
    recId = recRepository.save(legacy).getId();
  }

  @Test
  void allFourInsightEndpointsReturnOkWithConsent() throws Exception {
    mockMvc.perform(get("/api/copilot/insights/data-quality").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.thresholds").isMap())
        .andExpect(jsonPath("$.analysisAllowed").exists())
        .andExpect(jsonPath("$.limitationsAndUncertainty").isArray());

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alternatives").isArray());

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/evidence")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.recommendationId").value(recId))
        .andExpect(jsonPath("$.evidenceItems").isArray());

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isArray());
  }

  @Test
  void insightEndpointsRequireAuthentication() throws Exception {
    mockMvc.perform(get("/api/copilot/insights/data-quality"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/evidence"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void noConsentAndWrongOwnerReturnForbidden() throws Exception {
    MerchantUser noConsent = user("INSIGHTS-NO-CONSENT-SUB", "noconsent@test.local", "USER_insights_none");
    String noConsentAuth = "Bearer " + jwtSessionService.issueToken(noConsent);
    mockMvc.perform(get("/api/copilot/insights/data-quality").header("Authorization", noConsentAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/evidence")
            .header("Authorization", noConsentAuth))
        .andExpect(status().isForbidden());

    MerchantUser other = user("INSIGHTS-OTHER-SUB", "other@test.local", "USER_insights_other");
    String otherAuth = "Bearer " + jwtSessionService.issueToken(other);
    mockMvc.perform(post("/api/consent")
            .header("Authorization", otherAuth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison")
            .header("Authorization", otherAuth))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit")
            .header("Authorization", otherAuth))
        .andExpect(status().isForbidden());
  }

  @Test
  void unknownRecommendationReturns404() throws Exception {
    mockMvc.perform(get("/api/copilot/recommendations/987654321/comparison")
            .header("Authorization", auth))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.status").value(404));
    mockMvc.perform(get("/api/copilot/recommendations/987654321/evidence")
            .header("Authorization", auth))
        .andExpect(status().isNotFound());
  }

  @Test
  void legacyRowReturnsEmptyCollectionsRatherThanServerError() throws Exception {
    MvcResult evidence = mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/evidence")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.evidenceItems").isArray())
        .andExpect(jsonPath("$.evidenceItems.length()").value(0))
        .andReturn();
    org.assertj.core.api.Assertions.assertThat(
        evidence.getResponse().getContentAsString()).contains("immutableSnapshotJson");

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/comparison")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alternatives.length()").value(0));

    mockMvc.perform(get("/api/copilot/recommendations/" + recId + "/audit")
            .header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
  }
}
