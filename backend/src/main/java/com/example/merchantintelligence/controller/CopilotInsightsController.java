package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.DataQualityPanelResponse;
import com.example.merchantintelligence.dto.LifecycleAuditResponse;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.RecommendationComparison;
import com.example.merchantintelligence.dto.RecommendationEvidenceResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.CopilotService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only explainability endpoints (data quality, option comparison, evidence trace and
 * lifecycle audit) served on distinct sub-paths alongside the core Copilot controller.
 */
@RestController
@RequestMapping("/api/copilot")
public class CopilotInsightsController {

  private final CopilotService copilotService;

  public CopilotInsightsController(CopilotService copilotService) {
    this.copilotService = copilotService;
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
}
