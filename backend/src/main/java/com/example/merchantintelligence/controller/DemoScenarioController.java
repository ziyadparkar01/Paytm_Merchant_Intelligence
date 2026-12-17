package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.ConsentService;
import com.example.merchantintelligence.service.SyntheticDemoScenarioService;
import com.example.merchantintelligence.service.SyntheticDemoScenarioService.DemoLoadResult;
import com.example.merchantintelligence.service.SyntheticDemoScenarioService.DemoScenarioInfo;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoints for listing, loading, and downloading deterministic synthetic demonstration
 * merchant scenarios without touching non-synthetic workspaces.
 */
@RestController
@RequestMapping("/api/demo")
public class DemoScenarioController {

  private final SyntheticDemoScenarioService scenarioService;
  private final ConsentService consentService;

  public DemoScenarioController(
      SyntheticDemoScenarioService scenarioService,
      ConsentService consentService) {
    this.scenarioService = scenarioService;
    this.consentService = consentService;
  }

  @GetMapping("/scenarios")
  public List<DemoScenarioInfo> listScenarios() {
    return scenarioService.listScenarios();
  }

  @PostMapping("/scenarios/{key}/load")
  public DemoLoadResult loadScenario(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable String key) {
    consentService.requireActiveConsent(principal.subject());
    return scenarioService.loadScenarioForUser(principal.subject(), key);
  }

  @GetMapping("/scenarios/{key}/post-csv")
  public ResponseEntity<byte[]> downloadPostInterventionCsv(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable String key) {
    consentService.requireActiveConsent(principal.subject());
    String csv = scenarioService.buildPostInterventionCsv(key);
    String safeKey = key.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"demo-post-" + safeKey + ".csv\"")
        .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
        .body(csv.getBytes(StandardCharsets.UTF_8));
  }
}
