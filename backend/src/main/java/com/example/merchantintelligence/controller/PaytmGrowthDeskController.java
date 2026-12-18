package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.model.GrowthEngagement;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.PaytmGrowthDeskService;
import com.example.merchantintelligence.service.PaytmGrowthDeskService.GrowthDeskOverview;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Server-side role-enforced Paytm Growth Desk endpoints.
 */
@RestController
@RequestMapping("/api/growth-desk")
public class PaytmGrowthDeskController {

  private final PaytmGrowthDeskService growthDeskService;

  public PaytmGrowthDeskController(PaytmGrowthDeskService growthDeskService) {
    this.growthDeskService = growthDeskService;
  }

  @GetMapping("/merchants")
  public GrowthDeskOverview listMerchants(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam(required = false) String category,
      @RequestParam(required = false) String segment,
      @RequestParam(required = false) String opportunity,
      @RequestParam(required = false) String engagementStatus) {
    return growthDeskService.listOpportunities(
        principal.subject(), category, segment, opportunity, engagementStatus);
  }

  @PostMapping("/engagements")
  public GrowthEngagement recordEngagement(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestBody Map<String, String> body) {
    return growthDeskService.recordEngagement(
        principal.subject(),
        body.get("merchantId"),
        body.get("opportunityClass"),
        body.get("productFit"),
        body.get("engagementStatus"),
        body.get("actionPlan"),
        body.get("notes"));
  }
}
