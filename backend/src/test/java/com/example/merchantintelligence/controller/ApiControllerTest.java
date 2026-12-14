package com.example.merchantintelligence.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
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
class ApiControllerTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private MerchantUserRepository userRepository;

  @Autowired
  private JwtSessionService jwtSessionService;

  private String authHeader;

  @BeforeEach
  void setUpAuth() {
    LocalDateTime now = LocalDateTime.now();
    MerchantUser user = userRepository.findByGoogleSub("TEST-GOOGLE-SUB")
        .orElseGet(() -> userRepository.save(new MerchantUser(
            "TEST-GOOGLE-SUB",
            "merchant@test.local",
            "Test Merchant",
            null,
            "Metro Stores",
            "GOOGLE",
            now,
            now
        )));
    authHeader = "Bearer " + jwtSessionService.issueToken(user);
  }

  @Test
  void healthAndAuthConfigEndpointsArePublic() throws Exception {
    mockMvc.perform(get("/api/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));

    mockMvc.perform(get("/api/auth/config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.googleEnabled").value(true))
        .andExpect(jsonPath("$.demoLoginEnabled").value(true));
  }

  @Test
  void protectedEndpointsRejectUnauthenticatedRequestsWithJson401() throws Exception {
    mockMvc.perform(get("/api/dashboard"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.message", containsString("Authentication required")));
  }

  @Test
  void demoLoginAndMeEndpointWorkWithSessionJwt() throws Exception {
    mockMvc.perform(post("/api/auth/demo"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token").isNotEmpty())
        .andExpect(jsonPath("$.user.authProvider").value("DEMO_PREVIEW"));

    mockMvc.perform(get("/api/auth/me").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value("merchant@test.local"));
  }

  @Test
  void dashboardAndFilteredTransactionsReturnSeededDtoPayloads() throws Exception {
    mockMvc.perform(get("/api/dashboard").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalTransactions").value(180))
        .andExpect(jsonPath("$.totalTransactionValue").value(greaterThan(0.0)));

    mockMvc.perform(get("/api/transactions")
            .header("Authorization", authHeader)
            .param("status", "FAILED")
            .param("paymentMethod", "CARD"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$[0].status").value("FAILED"))
        .andExpect(jsonPath("$[0].paymentMethod").value("CARD"));
  }

  @Test
  void pagedSearchSupportsSearchAndPagination() throws Exception {
    mockMvc.perform(get("/api/transactions/search")
            .header("Authorization", authHeader)
            .param("search", "PMI-0001")
            .param("page", "0")
            .param("size", "10"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalElements").value(1))
        .andExpect(jsonPath("$.items[0].referenceId").value("PMI-0001"));
  }

  @Test
  void periodAnalyticsSupportsWeeklyAndMonthlyAndRejectsInvalidGranularity() throws Exception {
    mockMvc.perform(get("/api/analytics/period")
            .header("Authorization", authHeader)
            .param("granularity", "weekly"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(greaterThan(0))));

    mockMvc.perform(get("/api/analytics/period")
            .header("Authorization", authHeader)
            .param("granularity", "monthly"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(greaterThan(0))));

    mockMvc.perform(get("/api/analytics/period")
            .header("Authorization", authHeader)
            .param("granularity", "hourly"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(400));
  }

  @Test
  void smartAnalyticsReturnsComparisonsFailuresPeakAndRecommendations() throws Exception {
    mockMvc.perform(get("/api/analytics/smart").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.weeklyComparison.label").value("Last 7 Days vs Previous 7 Days"))
        .andExpect(jsonPath("$.channelReliability", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$.topFailureReasons", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$.recommendations", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$.businessSummary").isNotEmpty());
  }

  @Test
  void reconciliationEndpointReturnsSummaryBatchesAndExceptions() throws Exception {
    mockMvc.perform(get("/api/reconciliation").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.summary.totalSuccessfulCount").value(greaterThan(0)))
        .andExpect(jsonPath("$.summary.discrepancyCount").value(greaterThan(0)))
        .andExpect(jsonPath("$.summary.unmatchedCount").value(greaterThan(0)))
        .andExpect(jsonPath("$.batches", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$.exceptions", hasSize(greaterThan(0))));
  }

  @Test
  void assistantReturnsStructuredBadRequestWhenQuestionIsBlank() throws Exception {
    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"   \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.message", containsString("blank")));
  }

  @Test
  void assistantReturnsVerifiedAnswerForKeyMerchantQuestions() throws Exception {
    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"How many transactions failed this week?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.mode").value("DETERMINISTIC_VERIFIED"))
        .andExpect(jsonPath("$.answer", containsString("failed")))
        .andExpect(jsonPath("$.verifiedFacts", hasSize(greaterThan(0))));

    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Which day had the highest transaction value?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.mode").value("DETERMINISTIC_VERIFIED"))
        .andExpect(jsonPath("$.answer", containsString("highest successful transaction value")));

    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"Any settlement discrepancies?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer", containsString("Reconciliation summary")))
        .andExpect(jsonPath("$.table.rows", hasSize(greaterThan(0))));

    mockMvc.perform(get("/api/assistant/summary").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").isNotEmpty())
        .andExpect(jsonPath("$.table.columns", hasSize(greaterThan(0))))
        .andExpect(jsonPath("$.verifiedFacts", hasSize(greaterThan(0))));
  }
}
