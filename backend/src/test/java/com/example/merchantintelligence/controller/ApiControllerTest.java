package com.example.merchantintelligence.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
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
  private TransactionRepository txRepository;

  @Autowired
  private JwtSessionService jwtSessionService;

  private String authHeader;

  @BeforeEach
  void setUpAuth() {
    LocalDateTime now = LocalDateTime.now();
    if (txRepository.countByMerchantId(Transaction.DEFAULT_DEMO_MERCHANT_ID) == 0) {
      String mid = Transaction.DEFAULT_DEMO_MERCHANT_ID;
      txRepository.saveAll(List.of(
          new Transaction(mid, "PMI-0001", "Aarav Traders", "UPI", "PAYTM_UPI_QR",
              new BigDecimal("2500.00"), BigDecimal.ZERO, new BigDecimal("2500.00"),
              "SUCCESS", null, "SETTLED", "SET-101", now.minusDays(2), now.minusDays(1)),
          new Transaction(mid, "PMI-0002", "Neha Boutique", "CARD", "CREDIT_CARD",
              new BigDecimal("4200.00"), new BigDecimal("77.70"), new BigDecimal("4050.00"),
              "SUCCESS", null, "DISCREPANCY", "SET-101", now.minusDays(3), now.minusDays(2)),
          new Transaction(mid, "PMI-0003", "Rohan Electronics", "CARD", "CREDIT_CARD",
              new BigDecimal("1800.00"), BigDecimal.ZERO, BigDecimal.ZERO,
              "FAILED", "BANK_TIMEOUT", "NOT_APPLICABLE", null, now.minusDays(1), null),
          new Transaction(mid, "PMI-0004", "Priya Mart", "UPI", "PAYTM_SOUNDBOX_UPI",
              new BigDecimal("850.00"), BigDecimal.ZERO, new BigDecimal("850.00"),
              "SUCCESS", null, "PENDING_SETTLEMENT", null, now, null),
          new Transaction(mid, "PMI-0005", "Kiran Pharmacy", "NETBANKING", "NETBANKING",
              new BigDecimal("3100.00"), new BigDecimal("43.40"), new BigDecimal("3056.60"),
              "SUCCESS", null, "UNMATCHED", null, now.minusDays(5), null),
          new Transaction(mid, "PMI-0006", "Vikram Hardware", "CARD", "DEBIT_CARD",
              new BigDecimal("1250.00"), BigDecimal.ZERO, BigDecimal.ZERO,
              "FAILED", "ISSUER_DECLINED", "NOT_APPLICABLE", null, now.minusDays(8), null),
          new Transaction(mid, "PMI-0007", "Ananya Cafe", "WALLET", "PAYTM_WALLET",
              new BigDecimal("640.00"), new BigDecimal("5.44"), new BigDecimal("634.56"),
              "SUCCESS", null, "SETTLED", "SET-102", now.minusDays(10), now.minusDays(9)),
          new Transaction(mid, "PMI-0008", "Suresh Textiles", "UPI", "OTHER_UPI",
              new BigDecimal("1950.00"), BigDecimal.ZERO, new BigDecimal("1950.00"),
              "SUCCESS", null, "SETTLED", "SET-103", now.minusDays(14), now.minusDays(13)),
          new Transaction(mid, "PMI-0009", "Meera Organics", "CARD", "CREDIT_CARD",
              new BigDecimal("3600.00"), new BigDecimal("66.60"), new BigDecimal("3533.40"),
              "SUCCESS", null, "SETTLED", "SET-104", now.minusDays(22), now.minusDays(21)),
          new Transaction(mid, "PMI-0010", "Kabir Stationery", "UPI", "PAYTM_UPI_QR",
              new BigDecimal("480.00"), BigDecimal.ZERO, new BigDecimal("480.00"),
              "SUCCESS", null, "SETTLED", "SET-105", now.minusDays(28), now.minusDays(27))
      ));
    }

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
        .andExpect(jsonPath("$.totalTransactions").value(10))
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

  @Test
  void assistantEndpointSupportsHindiHinglishAndKannadaLangParameter() throws Exception {
    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"How many transactions failed this week?\",\"lang\":\"hi\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.mode").value("DETERMINISTIC_VERIFIED"))
        .andExpect(jsonPath("$.answer", containsString("विफल")))
        .andExpect(jsonPath("$.answer", containsString("₹")));

    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"How many transactions failed this week?\",\"lang\":\"hinglish\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.mode").value("DETERMINISTIC_VERIFIED"))
        .andExpect(jsonPath("$.answer", containsString("fail hue")))
        .andExpect(jsonPath("$.answer", containsString("₹")));

    mockMvc.perform(post("/api/assistant")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"How many transactions failed this week?\",\"lang\":\"kn\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.mode").value("DETERMINISTIC_VERIFIED"))
        .andExpect(jsonPath("$.answer", containsString("ವಿಫಲವಾಗಿವೆ")))
        .andExpect(jsonPath("$.answer", containsString("₹")));
  }
}
