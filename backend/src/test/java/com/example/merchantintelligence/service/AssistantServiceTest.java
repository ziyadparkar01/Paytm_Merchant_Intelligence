package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.example.merchantintelligence.dto.AssistantRequest.ChatTurn;
import com.example.merchantintelligence.dto.AssistantResponse;
import org.springframework.test.util.ReflectionTestUtils;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AssistantServiceTest {

  @Mock
  private TransactionRepository repository;

  @Mock
  private LlmClient llmClient;

  private AssistantService assistantService;

  @BeforeEach
  void setUp() {
    MerchantService merchantService = new MerchantService(repository);
    AnalyticsService analyticsService = new AnalyticsService(repository);
    ReconciliationService reconciliationService = new ReconciliationService(repository);

    assistantService = new AssistantService(
        repository,
        merchantService,
        analyticsService,
        reconciliationService,
        llmClient,
        new ObjectMapper().findAndRegisterModules()
    );
  }

  private void stubDemoMerchantDataset() {
    LocalDate today = LocalDate.now();
    LocalDateTime todayTx = today.atTime(13, 15);
    LocalDateTime bestDayTx = today.minusDays(4).atTime(19, 30);

    List<Transaction> all = List.of(
        new Transaction(
            "PMI-1", "Aarav Traders", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("14500.00"), BigDecimal.ZERO, new BigDecimal("14500.00"),
            "SUCCESS", null, "PENDING_SETTLEMENT", null, todayTx, null
        ),
        new Transaction(
            "PMI-2", "Neha Boutique", "CARD", "CREDIT_CARD",
            new BigDecimal("24500.00"), new BigDecimal("453.25"), new BigDecimal("24000.00"),
            "SUCCESS", null, "DISCREPANCY", "SET-1", bestDayTx, bestDayTx.plusDays(1)
        ),
        new Transaction(
            "PMI-3", "Rohan Electronics", "CARD", "CREDIT_CARD",
            new BigDecimal("1200.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "BANK_TIMEOUT", "NOT_APPLICABLE", null, todayTx.minusHours(1), null
        )
    );

    String mid = Transaction.DEFAULT_DEMO_MERCHANT_ID;
    when(repository.findByMerchantIdOrderByTransactionTimeDesc(mid)).thenReturn(all);
    when(repository.findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeDesc(mid, "SUCCESS"))
        .thenReturn(List.of(all.get(0), all.get(1)));
    when(repository.countByMerchantId(mid)).thenReturn(3L);
    when(repository.countByMerchantIdAndStatusIgnoreCase(mid, "SUCCESS")).thenReturn(2L);
    when(repository.countByMerchantIdAndStatusIgnoreCase(mid, "FAILED")).thenReturn(1L);
    when(repository.sumAmountByMerchantAndStatus(mid, "SUCCESS"))
        .thenReturn(new BigDecimal("39000.00"));
    when(repository.summarizeSuccessfulByMerchantAndPaymentMethod(mid)).thenReturn(List.of(
        new Object[]{"CARD", new BigDecimal("24500.00"), 1L},
        new Object[]{"UPI", new BigDecimal("14500.00"), 1L}
    ));
    when(repository.sumAmountByMerchantStatusAndTimeRange(eq(mid), eq("SUCCESS"), any(), any()))
        .thenReturn(new BigDecimal("14500.00"));
    when(repository.countByMerchantStatusAndTimeRange(eq(mid), eq("SUCCESS"), any(), any()))
        .thenReturn(1L);
    when(repository.countByMerchantStatusAndTimeRange(eq(mid), eq("FAILED"), any(), any()))
        .thenReturn(1L);
  }

  @Test
  void answersHighestDayAndMonthlyPerformanceDeterministicallyWhenNoLlmConfigured() {
    stubDemoMerchantDataset();
    when(llmClient.isConfigured()).thenReturn(false);

    String bestDate = LocalDate.now().minusDays(4).toString();
    AssistantResponse highest = assistantService.ask("Which day had the highest transaction value?");
    assertThat(highest.mode()).isEqualTo("DETERMINISTIC_VERIFIED");
    assertThat(highest.answer()).contains(bestDate).contains("₹24500.00");

    AssistantResponse monthly = assistantService.ask("Summarise my monthly performance.");
    assertThat(monthly.answer()).contains("₹39000").contains("CARD");
  }

  @Test
  void usesLlmGroundedModeWhenConfiguredAndFallsBackOnFailure() {
    stubDemoMerchantDataset();
    when(llmClient.isConfigured()).thenReturn(true);
    when(llmClient.generateGroundedAnswer(anyString(), anyString()))
        .thenReturn(Optional.of("You received ₹14500.00 today across 1 successful payment."));

    AssistantResponse grounded = assistantService.ask("How much money did I receive today?");
    assertThat(grounded.mode()).isEqualTo("LLM_GROUNDED");
    assertThat(grounded.answer()).contains("₹14500.00");
    assertThat(grounded.verifiedFacts()).isNotEmpty();

    when(llmClient.generateGroundedAnswer(anyString(), anyString()))
        .thenReturn(Optional.empty());
    AssistantResponse fallback = assistantService.ask("How many transactions failed this week?");
    assertThat(fallback.mode()).isEqualTo("DETERMINISTIC_VERIFIED");
    assertThat(fallback.answer()).contains("1 transactions failed");
  }

  @Test
  void answersCounterpartySearchSentVsReceivedAndMonthlyQueriesForStatementUsers() {
    when(llmClient.isConfigured()).thenReturn(false);

    String gpayMid = "USER_gpay_test";
    LocalDateTime octTx = LocalDateTime.of(2026, 10, 15, 14, 30);
    LocalDateTime novTx = LocalDateTime.of(2026, 11, 20, 19, 45);
    List<Transaction> gpayRows = List.of(
        new Transaction(
            gpayMid, "128631577605", "Shazia Parkar", "UPI", "GPAY_RECEIVED",
            new BigDecimal("2500.00"), BigDecimal.ZERO, new BigDecimal("2500.00"),
            "SUCCESS", null, "SETTLED", "PDF-1", novTx, novTx
        ),
        new Transaction(
            gpayMid, "624587308108", "Dominos Pizza", "UPI", "GPAY_SENT",
            new BigDecimal("450.00"), BigDecimal.ZERO, new BigDecimal("450.00"),
            "SUCCESS", null, "SETTLED", "PDF-2", octTx, octTx
        )
    );

    when(repository.findByMerchantIdOrderByTransactionTimeDesc(gpayMid)).thenReturn(gpayRows);
    when(repository.findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeDesc(gpayMid, "SUCCESS"))
        .thenReturn(gpayRows);
    when(repository.countByMerchantId(gpayMid)).thenReturn(2L);
    when(repository.countByMerchantIdAndStatusIgnoreCase(gpayMid, "SUCCESS")).thenReturn(2L);
    when(repository.countByMerchantIdAndStatusIgnoreCase(gpayMid, "FAILED")).thenReturn(0L);
    when(repository.sumAmountByMerchantAndStatus(gpayMid, "SUCCESS"))
        .thenReturn(new BigDecimal("2950.00"));
    when(repository.summarizeSuccessfulByMerchantAndPaymentMethod(gpayMid))
        .thenReturn(List.<Object[]>of(new Object[]{"UPI", new BigDecimal("2950.00"), 2L}));
    when(repository.sumAmountByMerchantStatusAndTimeRange(eq(gpayMid), eq("SUCCESS"), any(), any()))
        .thenReturn(BigDecimal.ZERO);
    when(repository.countByMerchantStatusAndTimeRange(eq(gpayMid), anyString(), any(), any()))
        .thenReturn(0L);

    AssistantResponse flow = assistantService.ask(gpayMid, "How much did I spend vs receive?");
    assertThat(flow.answer()).contains("sent ₹450.00").contains("received ₹2500.00");
    assertThat(flow.table()).isNotNull();
    assertThat(flow.table().rows()).hasSize(3);
    assertThat(flow.highlights()).contains("₹450.00", "₹2500.00");

    AssistantResponse dominos = assistantService.ask(gpayMid, "How much did I pay Dominos?");
    assertThat(dominos.answer()).contains("Paid ₹450.00").contains("Dominos Pizza");
    assertThat(dominos.table()).isNotNull();
    assertThat(dominos.table().columns()).contains("Counterparty", "Amount");
    assertThat(dominos.table().rows()).hasSize(1);
    assertThat(dominos.highlights()).contains("dominos", "Dominos Pizza");

    AssistantResponse oct = assistantService.ask(gpayMid, "Show my October spending");
    assertThat(oct.answer()).contains("Oct 2026").contains("Sent ₹450.00");
    assertThat(oct.table()).isNotNull();
    assertThat(oct.table().rows()).hasSize(1);

    AssistantResponse largest = assistantService.ask(gpayMid, "What was my largest transaction?");
    assertThat(largest.answer()).contains("₹2500.00").contains("Shazia Parkar");
    assertThat(largest.table()).isNotNull();

    AssistantResponse senders = assistantService.ask(gpayMid, "Who sent me the most money?");
    assertThat(senders.answer()).contains("Shazia Parkar").contains("₹2500.00");
    assertThat(senders.suggestedQuestions()).isNotEmpty();

    AssistantResponse summary = assistantService.summarizeWorkspace(gpayMid);
    assertThat(summary.answer()).contains("₹450.00").contains("₹2500.00");
    assertThat(summary.table()).isNotNull();
    assertThat(summary.table().rows()).hasSize(2);

    AssistantResponse categories = assistantService.ask(gpayMid, "Categorize my expenses");
    assertThat(categories.answer()).contains("Food & Dining").contains("₹450.00");
    assertThat(categories.table()).isNotNull();
    assertThat(categories.table().columns()).contains("Category", "Txns", "Total Amount");

    AssistantResponse coaching = assistantService.ask(gpayMid, "Give me advice to save money");
    assertThat(coaching.answer())
        .contains("Food & Dining")
        .contains("₹450.00")
        .contains("₹90.00");

    AssistantResponse foodOnly = assistantService.ask(gpayMid, "How much did I spend on food?");
    assertThat(foodOnly.answer()).contains("Food & Dining").contains("₹450.00").contains("Dominos Pizza");
    assertThat(foodOnly.table()).isNotNull();

    AssistantResponse highPayments = assistantService.ask(gpayMid, "Show payments above 1000");
    assertThat(highPayments.answer()).contains("₹2500.00");
    assertThat(highPayments.table()).isNotNull();
    assertThat(highPayments.table().rows()).hasSize(1);

    AssistantResponse smallest = assistantService.ask(gpayMid, "What is my smallest payment?");
    assertThat(smallest.answer()).contains("₹450.00").contains("Dominos Pizza");

    AssistantResponse followUp = assistantService.ask(
        gpayMid,
        "Any above 100?",
        List.of(new ChatTurn("user", "How much did I pay Dominos?"))
    );
    assertThat(followUp.answer()).contains("Dominos Pizza").contains("₹450.00");
    assertThat(followUp.table()).isNotNull();

    AssistantResponse followUpUnder = assistantService.ask(
        gpayMid,
        "Under 500?",
        List.of(new ChatTurn("user", "How much did I pay Dominos?"))
    );
    assertThat(followUpUnder.answer()).contains("Dominos Pizza").contains("₹450.00");

    when(llmClient.isConfigured()).thenReturn(true);
    when(llmClient.generateGroundedAnswer(anyString(), anyList(), anyString()))
        .thenReturn(Optional.of("Follow-up verified: Dominos Pizza was ₹450.00."));
    AssistantResponse llmTurn = assistantService.ask(
        gpayMid,
        "Any above 100?",
        List.of(new ChatTurn("user", "How much did I pay Dominos?"))
    );
    assertThat(llmTurn.mode()).isEqualTo("LLM_GROUNDED");
    assertThat(llmTurn.answer()).contains("Dominos Pizza");
  }

  @Test
  void autoDetectsGeminiAndGroqProvidersInOpenAiCompatibleClient() {
    OpenAiCompatibleLlmClient gemini = new OpenAiCompatibleLlmClient(
        "", "AIzaTestGeminiKey123", "", new ObjectMapper());
    assertThat(ReflectionTestUtils.getField(gemini, "apiUrl"))
        .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions");
    assertThat(ReflectionTestUtils.getField(gemini, "model"))
        .isEqualTo("gemini-3.5-flash-lite");

    OpenAiCompatibleLlmClient geminiAq = new OpenAiCompatibleLlmClient(
        "", "AQ.TestGeminiKey123", "", new ObjectMapper());
    assertThat(ReflectionTestUtils.getField(geminiAq, "apiUrl"))
        .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions");
    assertThat(ReflectionTestUtils.getField(geminiAq, "model"))
        .isEqualTo("gemini-3.5-flash-lite");

    OpenAiCompatibleLlmClient groq = new OpenAiCompatibleLlmClient(
        "", "gsk_TestGroqKey123", "", new ObjectMapper());
    assertThat(ReflectionTestUtils.getField(groq, "apiUrl"))
        .isEqualTo("https://api.groq.com/openai/v1/chat/completions");
    assertThat(ReflectionTestUtils.getField(groq, "model"))
        .isEqualTo("llama-3.3-70b-versatile");
  }
}
