package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.model.MdrRateCard;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.MdrRateCardImportService;
import com.example.merchantintelligence.service.MdrRateCardImportService.RateCardImportResult;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Loadable MDR rate-card CSV import, listing, and approval workflow endpoints.
 */
@RestController
@RequestMapping("/api/copilot/mdr/rate-cards")
public class MdrRateCardController {

  private final MdrRateCardImportService rateCardService;

  public MdrRateCardController(MdrRateCardImportService rateCardService) {
    this.rateCardService = rateCardService;
  }

  @GetMapping
  public List<MdrRateCard> list(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    return rateCardService.listRateCards(principal.subject());
  }

  @PostMapping("/import")
  public RateCardImportResult importCsv(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam("file") MultipartFile file) {
    return rateCardService.importCsv(principal.subject(), file);
  }

  @PostMapping("/{id}/status")
  public MdrRateCard transitionStatus(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @PathVariable Long id,
      @RequestBody Map<String, String> body) {
    String targetStatus = body != null ? body.get("status") : "";
    return rateCardService.transitionApproval(principal.subject(), id, targetStatus);
  }
}
