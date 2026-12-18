package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationRequest;
import com.example.merchantintelligence.dto.PaymentMixPayload.MdrSimulationResponse;
import com.example.merchantintelligence.dto.PaymentMixPayload.MerchantOpportunityScore;
import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.ConsentService;
import com.example.merchantintelligence.service.MdrScenarioSimulatorService;
import com.example.merchantintelligence.service.MerchantOpportunityScoringService;
import com.example.merchantintelligence.service.PaymentMixAnalyticsService;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for payment-mix intelligence, deterministic opportunity scoring,
 * and BigDecimal MDR commercial scenario simulation.
 */
@RestController
@RequestMapping("/api/copilot")
public class PaymentMixController {

  private final PaymentMixAnalyticsService paymentMixAnalyticsService;
  private final MerchantOpportunityScoringService opportunityScoringService;
  private final MdrScenarioSimulatorService mdrScenarioSimulatorService;
  private final ConsentService consentService;

  public PaymentMixController(
      PaymentMixAnalyticsService paymentMixAnalyticsService,
      MerchantOpportunityScoringService opportunityScoringService,
      MdrScenarioSimulatorService mdrScenarioSimulatorService,
      ConsentService consentService) {
    this.paymentMixAnalyticsService = paymentMixAnalyticsService;
    this.opportunityScoringService = opportunityScoringService;
    this.mdrScenarioSimulatorService = mdrScenarioSimulatorService;
    this.consentService = consentService;
  }

  @GetMapping("/payment-mix")
  public PaymentMixReport paymentMix(Authentication authentication) {
    String subject = requireSubject(authentication);
    return paymentMixAnalyticsService.analyzeForOwner(subject);
  }

  @GetMapping("/opportunity-score")
  public MerchantOpportunityScore opportunityScore(Authentication authentication) {
    String subject = requireSubject(authentication);
    return opportunityScoringService.scoreForOwner(subject);
  }

  @PostMapping("/mdr/simulate")
  public MdrSimulationResponse simulateMdr(
      Authentication authentication,
      @RequestBody MdrSimulationRequest request) {
    String subject = requireSubject(authentication);
    consentService.requireActiveConsent(subject);
    return mdrScenarioSimulatorService.simulate(request);
  }

  private String requireSubject(Authentication authentication) {
    if (authentication == null || !authentication.isAuthenticated()) {
      throw new BadCredentialsException("Authentication required.");
    }
    Object principal = authentication.getPrincipal();
    if (principal instanceof AuthenticatedMerchant merchant
        && merchant.subject() != null
        && !merchant.subject().isBlank()) {
      return merchant.subject();
    }
    String name = authentication.getName();
    if (name != null && !name.isBlank()) {
      return name;
    }
    throw new BadCredentialsException("Authenticated merchant subject not found.");
  }
}
