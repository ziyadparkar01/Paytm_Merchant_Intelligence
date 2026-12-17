package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.CopilotStatusResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.CopilotService;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Core Merchant Growth Copilot REST endpoints: readiness check, ML model provenance & metrics,
 * mandatory Java ML opportunity analysis, recommendation retrieval, and human approval workflow.
 */
@RestController
@RequestMapping("/api/copilot")
public class CopilotController {

  private final CopilotService copilotService;

  public CopilotController(CopilotService copilotService) {
    this.copilotService = copilotService;
  }

  @GetMapping("/status")
  public CopilotStatusResponse status(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return copilotService.getStatus(principal.subject());
  }

  @GetMapping("/model-info")
  public Map<String, Object> modelInfo() {
    return copilotService.getModelInfo();
  }

  @GetMapping("/opportunities")
  public List<CopilotRecommendationResponse> opportunities(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return copilotService.listRecommendations(principal.subject());
  }

  @GetMapping("/recommendations")
  public List<CopilotRecommendationResponse> list(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return copilotService.listRecommendations(principal.subject());
  }

  @GetMapping("/recommendations/{id}")
  public CopilotRecommendationResponse getOne(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.getRecommendation(principal.subject(), id);
  }

  @PostMapping("/analyze")
  public CopilotRecommendationResponse analyze(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return copilotService.analyzeAndRecommend(principal.subject());
  }

  @PostMapping("/recommendations/{id}/approve")
  public CopilotRecommendationResponse approve(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.approveRecommendation(principal.subject(), id);
  }

  @PostMapping("/recommendations/{id}/activate")
  public CopilotRecommendationResponse activate(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.activateRecommendation(principal.subject(), id);
  }

  @PostMapping("/recommendations/{id}/complete")
  public CopilotRecommendationResponse complete(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.completeRecommendation(principal.subject(), id);
  }

  @PostMapping("/recommendations/{id}/reject")
  public CopilotRecommendationResponse reject(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return copilotService.rejectRecommendation(principal.subject(), id);
  }
}
