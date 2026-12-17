package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.dto.ConsentStatusResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.ConsentService;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for checking, granting, and revoking DPDP merchant data processing consent.
 */
@RestController
@RequestMapping("/api/consent")
public class ConsentController {

  private final ConsentService consentService;

  public ConsentController(ConsentService consentService) {
    this.consentService = consentService;
  }

  @GetMapping
  public ConsentStatusResponse status(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return consentService.getStatus(principal.subject());
  }

  @PostMapping
  public ConsentStatusResponse grant(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestBody ConsentRequest request) {
    return consentService.grantConsent(principal.subject(), request);
  }

  @DeleteMapping
  public Map<String, Object> withdrawAndErase(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return consentService.withdrawConsentAndErase(principal.subject());
  }
}
