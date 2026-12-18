package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.DataQualityPanelResponse;
import com.example.merchantintelligence.dto.LifecycleAuditResponse;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationComparison;
import com.example.merchantintelligence.dto.RecommendationEvidenceResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.CopilotService;
import com.example.merchantintelligence.service.MerchantAlertService;
import com.example.merchantintelligence.service.MerchantAlertService.MerchantAlert;
import com.example.merchantintelligence.service.MerchantGrowthDecisionEngine;
import com.example.merchantintelligence.service.MerchantGrowthDecisionEngine.GrowthDecisionResult;
import com.example.merchantintelligence.service.MerchantReportService;
import com.example.merchantintelligence.service.WeeklyIntelligenceService;
import com.example.merchantintelligence.service.WeeklyIntelligenceService.WeeklySummaryResponse;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only explainability endpoints (data quality, option comparison, evidence trace,
 * lifecycle audit, alerts, weekly intelligence summary, and PDF report export) served on
 * distinct sub-paths alongside the core Copilot controller.
 */
@RestController
@RequestMapping("/api/copilot")
public class CopilotInsightsController {

  private final CopilotService copilotService;
  private final MerchantAlertService alertService;
  private final MerchantReportService reportService;
  private final WeeklyIntelligenceService weeklyIntelligenceService;
  private final MerchantGrowthDecisionEngine decisionEngine;

  public CopilotInsightsController(CopilotService copilotService) {
    this(copilotService, null, null, null, null);
  }

  public CopilotInsightsController(
      CopilotService copilotService,
      MerchantAlertService alertService,
      MerchantReportService reportService) {
    this(copilotService, alertService, reportService, null, null);
  }

  public CopilotInsightsController(
      CopilotService copilotService,
      MerchantAlertService alertService,
      MerchantReportService reportService,
      WeeklyIntelligenceService weeklyIntelligenceService) {
    this(copilotService, alertService, reportService, weeklyIntelligenceService, null);
  }

  @Autowired
  public CopilotInsightsController(
      CopilotService copilotService,
      MerchantAlertService alertService,
      MerchantReportService reportService,
      WeeklyIntelligenceService weeklyIntelligenceService,
      MerchantGrowthDecisionEngine decisionEngine) {
    this.copilotService = copilotService;
    this.alertService = alertService;
    this.reportService = reportService;
    this.weeklyIntelligenceService = weeklyIntelligenceService;
    this.decisionEngine = decisionEngine;
  }

  @GetMapping("/insights/data-quality")
  public DataQualityPanelResponse dataQuality(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return copilotService.getDataQualityPanel(principal.subject());
  }

  @GetMapping("/recommendations/{id}/comparison")
  public RecommendationComparison comparison(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.getComparison(principal.subject(), id);
  }

  @GetMapping("/recommendations/{id}/evidence")
  public RecommendationEvidenceResponse evidence(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.getEvidence(principal.subject(), id);
  }

  @GetMapping("/recommendations/{id}/audit")
  public List<LifecycleAuditResponse> audit(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.getAudit(principal.subject(), id);
  }

  @GetMapping("/alerts")
  public List<MerchantAlert> alerts(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return alertService.evaluateAlerts(principal.subject());
  }

  @GetMapping("/weekly-summary")
  public WeeklySummaryResponse weeklySummary(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return weeklyIntelligenceService.getWeeklySummary(principal.subject());
  }

  @GetMapping("/growth-decision")
  public GrowthDecisionResult growthDecision(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return decisionEngine.evaluateActiveMerchant(principal.subject());
  }

  @GetMapping("/report/export")
  public ResponseEntity<byte[]> exportReport(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    byte[] pdf = reportService.exportPdfReport(principal.subject());
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"merchant-copilot-report.pdf\"")
        .contentType(MediaType.APPLICATION_PDF)
        .body(pdf);
  }
}
