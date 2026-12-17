package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.ImpactMeasurementPayload.BaselineSnapshotResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMeasurementResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.PostInterventionUploadResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.ImpactWorkflowService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Phase 3 REST endpoints for immutable baseline snapshots, post-intervention CSV uploads,
 * before/after impact measurement, and measurement history.
 */
@RestController
@RequestMapping("/api/copilot")
public class CopilotImpactController {

  private final ImpactWorkflowService impactWorkflowService;

  public CopilotImpactController(ImpactWorkflowService impactWorkflowService) {
    this.impactWorkflowService = impactWorkflowService;
  }

  @GetMapping("/recommendations/{id}/baseline")
  public BaselineSnapshotResponse getBaseline(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return impactWorkflowService.getBaseline(principal.subject(), id);
  }

  @GetMapping("/recommendations/{id}/impact")
  public ImpactMeasurementResponse getImpact(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id) {
    return impactWorkflowService.getImpact(principal.subject(), id);
  }

  @PostMapping("/recommendations/{id}/impact/upload")
  public PostInterventionUploadResponse uploadPostIntervention(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id,
      @RequestParam("file") MultipartFile file) {
    return impactWorkflowService.uploadPostInterventionCsv(principal.subject(), id, file);
  }

  @PostMapping("/recommendations/{id}/impact/measure")
  public ImpactMeasurementResponse measureImpact(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id,
      @RequestParam(value = "batchId", required = false) String batchId) {
    return impactWorkflowService.measureImpact(principal.subject(), id, batchId);
  }

  @GetMapping("/impact/history")
  public List<ImpactMeasurementResponse> impactHistory(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return impactWorkflowService.getImpactHistory(principal.subject());
  }
}
