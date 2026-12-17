package com.example.merchantintelligence.controller;

import com.example.merchantintelligence.dto.ConnectGatewayRequest;
import com.example.merchantintelligence.dto.GatewayConnectionResponse;
import com.example.merchantintelligence.dto.LivePaymentIngestRequest;
import com.example.merchantintelligence.dto.SyncResultResponse;
import com.example.merchantintelligence.dto.TransactionResponse;
import com.example.merchantintelligence.dto.UserProfileResponse;
import com.example.merchantintelligence.security.JwtSessionService.AuthenticatedMerchant;
import com.example.merchantintelligence.service.AuthService;
import com.example.merchantintelligence.service.ConsentService;
import com.example.merchantintelligence.service.CsvImportService;
import com.example.merchantintelligence.service.GatewayService;
import com.example.merchantintelligence.service.LivePaymentStreamService;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * REST endpoints for merchant gateway connections, transaction sync, live payment streaming,
 * webhook ingestion, and CSV statement import.
 */
@RestController
@RequestMapping("/api")
public class GatewayController {

  private final GatewayService gatewayService;
  private final CsvImportService csvImportService;
  private final LivePaymentStreamService streamService;
  private final AuthService authService;
  private final ConsentService consentService;
  private final String webhookSecret;

  public GatewayController(
      GatewayService gatewayService,
      CsvImportService csvImportService,
      LivePaymentStreamService streamService,
      AuthService authService,
      ConsentService consentService,
      @Value("${app.webhook.secret:}") String webhookSecret) {
    this.gatewayService = gatewayService;
    this.csvImportService = csvImportService;
    this.streamService = streamService;
    this.authService = authService;
    this.consentService = consentService;
    this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim();
  }

  @GetMapping("/gateways")
  public List<GatewayConnectionResponse> listGateways(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return gatewayService.listConnections(principal.subject());
  }

  @GetMapping("/gateways/env-status")
  public Map<String, Object> envGatewayStatus(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return gatewayService.getEnvRazorpayStatus(principal.subject());
  }

  @PostMapping("/gateways/connect-env")
  public SyncResultResponse connectEnvRazorpay(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return gatewayService.connectEnvRazorpay(principal.subject());
  }

  @PostMapping("/gateways/connect")
  public SyncResultResponse connectGateway(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @Valid @RequestBody ConnectGatewayRequest request) {
    return gatewayService.connectAndSync(principal.subject(), request);
  }

  @PostMapping("/gateways/sync")
  public SyncResultResponse syncActiveGateway(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return gatewayService.syncActiveGateway(principal.subject());
  }

  @PostMapping("/gateways/switch")
  public UserProfileResponse switchMerchant(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestBody Map<String, String> body) {
    gatewayService.switchActiveMerchant(principal.subject(), body.get("merchantId"));
    return authService.getProfile(principal.subject());
  }

  @PostMapping("/payments/ingest")
  public TransactionResponse ingestAuthenticatedPayment(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @Valid @RequestBody LivePaymentIngestRequest request) {
    String activeMerchant = authService.getProfile(principal.subject()).activeMerchantId();
    return gatewayService.ingestLivePayment(activeMerchant, request);
  }

  @PostMapping("/payments/simulate")
  public TransactionResponse simulateLivePayment(
      @AuthenticationPrincipal AuthenticatedMerchant principal) {
    return gatewayService.simulateLivePayment(principal.subject());
  }

  @GetMapping(value = "/payments/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter streamPayments(@AuthenticationPrincipal AuthenticatedMerchant principal) {
    String activeMerchant = authService.getProfile(principal.subject()).activeMerchantId();
    return streamService.subscribe(activeMerchant);
  }

  @PostMapping("/webhooks/payments")
  public TransactionResponse receivePaymentWebhook(
      @RequestHeader(value = "X-Webhook-Secret", required = false) String providedSecret,
      @RequestParam(required = false) String merchantId,
      @Valid @RequestBody LivePaymentIngestRequest request) {
    if (webhookSecret.isBlank()) {
      throw new AccessDeniedException(
          "External payment webhooks are disabled until WEBHOOK_SECRET is configured.");
    }
    if (providedSecret == null || !MessageDigest.isEqual(
        webhookSecret.getBytes(StandardCharsets.UTF_8),
        providedSecret.trim().getBytes(StandardCharsets.UTF_8))) {
      throw new AccessDeniedException("Invalid webhook signature header.");
    }
    return gatewayService.ingestLivePayment(merchantId, request);
  }

  @PostMapping(value = "/transactions/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public SyncResultResponse importTransactionsCsv(
      @AuthenticationPrincipal AuthenticatedMerchant principal,
      @RequestParam("file") MultipartFile file) {
    consentService.requireActiveConsent(principal.subject());
    return csvImportService.importCsv(principal.subject(), file);
  }
}
