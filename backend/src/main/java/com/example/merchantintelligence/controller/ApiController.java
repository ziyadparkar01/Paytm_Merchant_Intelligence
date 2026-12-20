package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.AssistantRequest;
import com.example.merchantintelligence.dto.AssistantResponse;
import com.example.merchantintelligence.dto.DailyMetricResponse;
import com.example.merchantintelligence.dto.DashboardResponse;
import com.example.merchantintelligence.dto.InsightsResponse;
import com.example.merchantintelligence.dto.PagedTransactionResponse;
import com.example.merchantintelligence.dto.PeriodMetricResponse;
import com.example.merchantintelligence.dto.ReconciliationResponse;
import com.example.merchantintelligence.dto.SmartAnalyticsResponse;
import com.example.merchantintelligence.dto.TransactionResponse;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.AnalyticsService;
import com.example.merchantintelligence.service.AssistantService;
import com.example.merchantintelligence.service.AuthService;
import com.example.merchantintelligence.service.MerchantService;
import com.example.merchantintelligence.service.ReconciliationService;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API endpoints for dashboard metrics, transactions, analytics, reconciliation, and AI assistant.
 */
@RestController
@RequestMapping("/api")
public class ApiController {

  private final MerchantService service;
  private final AnalyticsService analyticsService;
  private final ReconciliationService reconciliationService;
  private final AssistantService assistantService;
  private final AuthService authService;

  public ApiController(
      MerchantService service,
      AnalyticsService analyticsService,
      ReconciliationService reconciliationService,
      AssistantService assistantService,
      AuthService authService) {
    this.service = service;
    this.analyticsService = analyticsService;
    this.reconciliationService = reconciliationService;
    this.assistantService = assistantService;
    this.authService = authService;
  }

  @GetMapping("/health")
  public Map<String, String> health() {
    return Map.of("status", "UP");
  }

  @GetMapping("/dashboard")
  public DashboardResponse dashboard(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return service.dashboard(resolveMerchantId(principal));
  }

  @GetMapping("/transactions")
  public List<TransactionResponse> transactions(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String paymentMethod,
      @RequestParam(required = false) String paymentChannel,
      @RequestParam(required = false) String settlementStatus,
      @RequestParam(required = false) String search,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
    return service.transactions(
        resolveMerchantId(principal),
        status, paymentMethod, paymentChannel, settlementStatus, search, from, to);
  }

  @GetMapping("/transactions/search")
  public PagedTransactionResponse searchTransactions(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String paymentMethod,
      @RequestParam(required = false) String paymentChannel,
      @RequestParam(required = false) String settlementStatus,
      @RequestParam(required = false) String search,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "25") int size) {
    return service.searchTransactions(
        resolveMerchantId(principal),
        status, paymentMethod, paymentChannel, settlementStatus, search, from, to, page, size);
  }

  @GetMapping("/analytics/daily")
  public List<DailyMetricResponse> daily(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return service.daily(resolveMerchantId(principal));
  }

  @GetMapping("/analytics/period")
  public List<PeriodMetricResponse> periodAnalytics(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam(defaultValue = "daily") String granularity) {
    return service.periodAnalytics(resolveMerchantId(principal), granularity);
  }

  @GetMapping("/analytics/smart")
  public SmartAnalyticsResponse smartAnalytics(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return analyticsService.getSmartAnalytics(resolveMerchantId(principal));
  }

  @GetMapping("/reconciliation")
  public ReconciliationResponse reconciliation(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return reconciliationService.getReconciliationReport(resolveMerchantId(principal));
  }

  @GetMapping("/insights")
  public InsightsResponse insights(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return service.insights(resolveMerchantId(principal));
  }

  @PostMapping("/assistant")
  public AssistantResponse assistant(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @Valid @RequestBody AssistantRequest request) {
    String ownerSub = principal != null ? principal.subject() : null;
    return assistantService.ask(
        resolveMerchantId(principal), ownerSub, request.question(), request.history(), request.lang());
  }

  @GetMapping("/assistant/summary")
  public AssistantResponse assistantSummary(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return assistantService.summarizeWorkspace(resolveMerchantId(principal));
  }

  private String resolveMerchantId(AuthenticatedMerchant principal) {
    if (principal == null || principal.subject() == null) {
      return Transaction.DEFAULT_DEMO_MERCHANT_ID;
    }
    return authService.getProfile(principal.subject()).activeMerchantId();
  }
}
