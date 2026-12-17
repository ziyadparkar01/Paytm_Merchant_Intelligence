package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.CopilotStatusResponse;
import com.example.merchantintelligence.exception.AiCoreUnavailableException;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Core AI Copilot orchestrating privacy-safe merchant telemetry, mandatory LLM risk detection &
 * explanation, RBI/NPCI compliance validation, and human-in-the-loop merchant approval.
 */
@Service
public class CopilotService {

  private static final BigDecimal MONTHLY_ELIGIBILITY_THRESHOLD = new BigDecimal("100000.00");
  private static final BigDecimal LARGE_UPI_TICKET_THRESHOLD = new BigDecimal("2000.00");
  private static final BigDecimal NEAR_THRESHOLD_LOWER = new BigDecimal("1800.00");
  private static final BigDecimal SCENARIO_MDR_RATE = new BigDecimal("0.003"); // 0.30% announced scenario

  private static final String COPILOT_SYSTEM_PROMPT = """
      You are Paytm Merchant Intelligence Copilot, an AI advisor helping Indian retail merchants
      retain large UPI payments (>₹2,000) without pushing customers to cash.

      POLICY & REGULATORY CONTEXT:
      - Shops collecting over ₹1,00,000/month on UPI may soon face MDR on UPI payments above ₹2,000 (announced, not yet live).
      - RBI / NPCI COMPLIANCE MANDATORY: You MUST NEVER suggest surcharging customers, passing MDR fees to customers,
        splitting bills below ₹2,000, or encouraging cash payments. Any such phrasing is rejected automatically.
      - Choose EXACTLY ONE best recommendedAction from this strict enum:
        1. "UPI_EMI" — Offer zero-surcharge UPI/Credit EMI on >₹2,000 tickets so customers pay digitally cleanly.
        2. "WORKING_CAPITAL_CREDIT" — Activate a Paytm merchant working-capital line to smooth margins & cashflow.
        3. "INSTANT_SETTLEMENT" — Enable faster same-day settlement when settlement lag is hurting merchant cash liquidity.
        4. "NO_ACTION_EXEMPT" — ONLY when monthlyUpiVolume < 100000 OR largeUpiCount == 0.

      RESPONSE FORMAT:
      Respond ONLY with a single raw valid JSON object (no markdown fences, no commentary outside JSON) with keys:
      {
        "atRiskCount": <integer count of high-ticket UPI transactions at cash-flight risk>,
        "atRiskVolume": <number in INR of those at-risk payments>,
        "riskLevel": "HIGH" | "MEDIUM" | "LOW",
        "whyExplanation": "<2-3 clear sentences explaining WHY these payments are at risk based strictly on the anonymized telemetry>",
        "recommendedAction": "UPI_EMI" | "WORKING_CAPITAL_CREDIT" | "INSTANT_SETTLEMENT" | "NO_ACTION_EXEMPT",
        "actionTitle": "<short crisp title>",
        "actionRationale": "<2 sentences why this single action keeps large payments digital>",
        "merchantBenefitSummary": "<concrete merchant retention/margin benefit in ₹>",
        "projectedRetainedMonthlyInr": <number in INR>,
        "complianceNotes": "<short note confirming RBI/NPCI zero-surcharge and DPDP compliance>"
      }
      """;

  private final TransactionRepository txRepo;
  private final MerchantUserRepository userRepo;
  private final CopilotRecommendationRepository recRepo;
  private final ConsentService consentService;
  private final LlmClient llmClient;
  private final ObjectMapper objectMapper;

  public CopilotService(
      TransactionRepository txRepo,
      MerchantUserRepository userRepo,
      CopilotRecommendationRepository recRepo,
      ConsentService consentService,
      LlmClient llmClient,
      ObjectMapper objectMapper) {
    this.txRepo = txRepo;
    this.userRepo = userRepo;
    this.recRepo = recRepo;
    this.consentService = consentService;
    this.llmClient = llmClient;
    this.objectMapper = objectMapper;
  }

  public CopilotStatusResponse getStatus(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    String mid = user.getActiveMerchantId();
    List<Transaction> all = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    long merchantReceipts = all.stream().filter(t -> !isConsumerOutgoing(t)).count();
    return new CopilotStatusResponse(
        consentService.hasActiveConsent(ownerSub),
        llmClient.isConfigured(),
        llmClient.isConfigured() ? llmClient.modelIdentifier() : "NONE",
        all.size(),
        merchantReceipts
    );
  }

  public List<CopilotRecommendationResponse> listRecommendations(String ownerSub) {
    MerchantUser user = loadUser(ownerSub);
    return recRepo.findByMerchantIdOrderByCreatedAtDesc(user.getActiveMerchantId()).stream()
        .map(CopilotRecommendationResponse::from)
        .toList();
  }

  public CopilotRecommendationResponse analyzeAndRecommend(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);

    if (!llmClient.isConfigured()) {
      throw new AiCoreUnavailableException(
          "AI Copilot core is offline: set LLM_API_KEY (Gemini, Groq, or OpenAI) on the backend to detect at-risk payments and generate recommendations.");
    }

    MerchantUser user = loadUser(ownerSub);
    String mid = user.getActiveMerchantId();
    List<Transaction> all = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
    List<Transaction> collections = all.stream().filter(t -> !isConsumerOutgoing(t)).toList();
    if (collections.isEmpty()) {
      throw new IllegalArgumentException(
          "No merchant payment collection transactions found in this workspace. Upload a merchant CSV/PDF statement first.");
    }

    AnonymizedTelemetry telemetry = buildAnonymizedTelemetry(collections);
    String telemetryJson;
    try {
      telemetryJson = objectMapper.writeValueAsString(telemetry.toPromptMap());
    } catch (Exception ex) {
      throw new IllegalStateException("Failed to serialize anonymized telemetry.", ex);
    }

    String rawAiResponse = llmClient
        .generateGroundedAnswer(
            COPILOT_SYSTEM_PROMPT,
            "Analyze this anonymized Paytm merchant telemetry and return ONLY JSON:\n" + telemetryJson)
        .orElseThrow(() -> new AiCoreUnavailableException(
            "AI Copilot model did not return a response. No fallback rules are permitted; verify LLM_API_KEY and retry."));

    JsonNode parsed = parseStrictJson(rawAiResponse);

    long atRiskCount = Math.max(0, parsed.path("atRiskCount").asLong(0));
    BigDecimal atRiskVolume = parseMoneyNode(parsed.path("atRiskVolume"));
    String riskLevel = parsed.path("riskLevel").asText("").trim().toUpperCase(Locale.ROOT);
    String whyExplanation = parsed.path("whyExplanation").asText("").trim();
    String recommendedAction = parsed.path("recommendedAction").asText("").trim().toUpperCase(Locale.ROOT);
    String actionTitle = parsed.path("actionTitle").asText("").trim();
    String actionRationale = parsed.path("actionRationale").asText("").trim();
    String merchantBenefitSummary = parsed.path("merchantBenefitSummary").asText("").trim();
    BigDecimal projectedRetainedMonthlyInr = parseMoneyNode(parsed.path("projectedRetainedMonthlyInr"));
    String complianceNotes = parsed.path("complianceNotes").asText(
        "RBI/NPCI compliant: zero customer surcharge, no bill splitting; DPDP anonymized telemetry.")
        .trim();

    if (!List.of("HIGH", "MEDIUM", "LOW").contains(riskLevel)) {
      riskLevel = telemetry.eligibleAbove1L() && telemetry.largeUpiCount() > 0 ? "HIGH" : "LOW";
    }
    if (atRiskVolume == null || atRiskVolume.compareTo(BigDecimal.ZERO) < 0) {
      atRiskVolume = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }
    if (projectedRetainedMonthlyInr == null || projectedRetainedMonthlyInr.compareTo(BigDecimal.ZERO) < 0) {
      projectedRetainedMonthlyInr = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    ComplianceGuardrail.assertCompliant(
        recommendedAction, whyExplanation, actionTitle, actionRationale, merchantBenefitSummary);

    CopilotRecommendation entity = new CopilotRecommendation(
        mid,
        ownerSub,
        telemetry.eligibleAbove1L(),
        telemetry.monthlyUpiVolume(),
        telemetry.largeUpiCount(),
        telemetry.largeUpiVolume(),
        atRiskCount,
        atRiskVolume.setScale(2, RoundingMode.HALF_UP),
        telemetry.projectedMdrCost(),
        riskLevel,
        whyExplanation,
        recommendedAction,
        actionTitle,
        actionRationale,
        merchantBenefitSummary,
        projectedRetainedMonthlyInr.setScale(2, RoundingMode.HALF_UP),
        truncate(complianceNotes, 400),
        llmClient.modelIdentifier(),
        LocalDateTime.now()
    );

    return CopilotRecommendationResponse.from(recRepo.save(entity));
  }

  public CopilotRecommendationResponse approveRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation already finalized as " + rec.getStatus() + ".");
    }

    String outcome = buildApprovedOutcome(rec);
    rec.approve(outcome, LocalDateTime.now());
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  public CopilotRecommendationResponse rejectRecommendation(String ownerSub, Long recommendationId) {
    consentService.requireActiveConsent(ownerSub);
    CopilotRecommendation rec = recRepo.findByIdAndOwnerSub(recommendationId, ownerSub)
        .orElseThrow(() -> new AccessDeniedException(
            "Recommendation not found or not owned by signed-in merchant."));

    if (!CopilotRecommendation.STATUS_PENDING.equals(rec.getStatus())) {
      throw new IllegalStateException("Recommendation already finalized as " + rec.getStatus() + ".");
    }

    rec.reject("Declined by merchant. No Paytm product or offer was activated.", LocalDateTime.now());
    return CopilotRecommendationResponse.from(recRepo.save(rec));
  }

  private String buildApprovedOutcome(CopilotRecommendation rec) {
    String actionLabel = switch (rec.getRecommendedAction()) {
      case "UPI_EMI" -> "UPI / Credit EMI enabled for checkouts above ₹2,000";
      case "WORKING_CAPITAL_CREDIT" -> "Merchant Working Capital Credit line pre-qualified";
      case "INSTANT_SETTLEMENT" -> "Same-day Instant Settlement activated";
      default -> "Zero-MDR UPI monitoring enabled";
    };
    return String.format(
        "%s for workspace %s. Projected monthly digital volume retained: ₹%s across %d high-ticket orders "
            + "(vs ₹%s estimated MDR exposure). Recorded under RBI/NPCI zero-surcharge & DPDP consent.",
        actionLabel,
        rec.getMerchantId(),
        rec.getProjectedRetainedMonthlyInr().setScale(0, RoundingMode.HALF_UP),
        rec.getAtRiskCount(),
        rec.getProjectedMdrCost().setScale(2, RoundingMode.HALF_UP)
    );
  }

  private BigDecimal parseMoneyNode(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return BigDecimal.ZERO;
    }
    if (node.isNumber()) {
      return node.decimalValue();
    }
    String raw = node.asText("").replaceAll("[^0-9.]", "");
    if (raw.isBlank()) {
      return BigDecimal.ZERO;
    }
    try {
      return new BigDecimal(raw);
    } catch (NumberFormatException ex) {
      return BigDecimal.ZERO;
    }
  }

  private JsonNode parseStrictJson(String rawResponse) {
    String trimmed = rawResponse == null ? "" : rawResponse.trim();
    if (trimmed.startsWith("```")) {
      trimmed = trimmed.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
    }
    int firstBrace = trimmed.indexOf('{');
    int lastBrace = trimmed.lastIndexOf('}');
    if (firstBrace >= 0 && lastBrace > firstBrace) {
      trimmed = trimmed.substring(firstBrace, lastBrace + 1);
    }
    try {
      return objectMapper.readTree(trimmed);
    } catch (Exception ex) {
      throw new AiCoreUnavailableException(
          "AI Copilot returned malformed JSON and refused to substitute fake rules.");
    }
  }

  private AnonymizedTelemetry buildAnonymizedTelemetry(List<Transaction> collections) {
    List<Transaction> successful = collections.stream()
        .filter(t -> "SUCCESS".equalsIgnoreCase(t.getStatus()))
        .toList();

    List<Transaction> upiSuccess = successful.stream()
        .filter(this::isUpi)
        .toList();

    LocalDate latestDate = collections.stream()
        .map(t -> t.getTransactionTime().toLocalDate())
        .max(LocalDate::compareTo)
        .orElse(LocalDate.now());
    LocalDate window30Start = latestDate.minusDays(29);

    BigDecimal trailing30Upi = upiSuccess.stream()
        .filter(t -> !t.getTransactionTime().toLocalDate().isBefore(window30Start))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    BigDecimal peakMonthUpi = upiSuccess.stream()
        .collect(Collectors.groupingBy(
            t -> YearMonth.from(t.getTransactionTime()),
            Collectors.reducing(BigDecimal.ZERO, Transaction::getAmount, BigDecimal::add)))
        .values().stream()
        .max(BigDecimal::compareTo)
        .orElse(BigDecimal.ZERO);

    BigDecimal monthlyUpiVolume = trailing30Upi.max(peakMonthUpi).setScale(2, RoundingMode.HALF_UP);
    boolean eligibleAbove1L = monthlyUpiVolume.compareTo(MONTHLY_ELIGIBILITY_THRESHOLD) >= 0;

    List<Transaction> largeUpiSuccess = upiSuccess.stream()
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .toList();

    long largeUpiCount = largeUpiSuccess.size();
    BigDecimal largeUpiVolume = largeUpiSuccess.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add)
        .setScale(2, RoundingMode.HALF_UP);

    long nearThresholdCount = upiSuccess.stream()
        .filter(t -> t.getAmount().compareTo(NEAR_THRESHOLD_LOWER) >= 0
            && t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) <= 0)
        .count();

    List<Transaction> largeAll = collections.stream()
        .filter(this::isUpi)
        .filter(t -> t.getAmount().compareTo(LARGE_UPI_TICKET_THRESHOLD) > 0)
        .toList();

    long largeFailedCount = largeAll.stream()
        .filter(t -> "FAILED".equalsIgnoreCase(t.getStatus()))
        .count();
    double largeFailureRatePct = largeAll.isEmpty()
        ? 0.0
        : Math.round(largeFailedCount * 1000.0 / largeAll.size()) / 10.0;

    long pendingSettlementLargeCount = largeUpiSuccess.stream()
        .filter(t -> !"SETTLED".equalsIgnoreCase(t.getSettlementStatus()))
        .count();

    BigDecimal totalUpiVol = upiSuccess.stream()
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    double largeSharePct = totalUpiVol.compareTo(BigDecimal.ZERO) > 0
        ? Math.round(largeUpiVolume.doubleValue() * 1000.0 / totalUpiVol.doubleValue()) / 10.0
        : 0.0;

    BigDecimal projectedMdr = eligibleAbove1L
        ? largeUpiVolume.multiply(SCENARIO_MDR_RATE).setScale(2, RoundingMode.HALF_UP)
        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    // Anonymize counterparties into Buyer-01, Buyer-02... so NO PII leaves the backend.
    Map<String, String> anonMap = new HashMap<>();
    List<String> anonymizedLargeSamples = largeAll.stream()
        .sorted(Comparator.comparing(Transaction::getAmount).reversed())
        .limit(12)
        .map(t -> {
          String raw = t.getCustomerLabel() == null ? "unknown" : t.getCustomerLabel().trim();
          String alias = anonMap.computeIfAbsent(raw, k -> String.format("Buyer-%02d", anonMap.size() + 1));
          return t.getTransactionTime().toLocalDate()
              + " | " + alias
              + " | ₹" + t.getAmount().setScale(0, RoundingMode.HALF_UP)
              + " | " + t.getPaymentChannel()
              + " | " + t.getStatus()
              + " | " + (t.getSettlementStatus() == null ? "UNKNOWN" : t.getSettlementStatus());
        })
        .toList();

    return new AnonymizedTelemetry(
        collections.size(),
        upiSuccess.size(),
        monthlyUpiVolume,
        eligibleAbove1L,
        largeUpiCount,
        largeUpiVolume,
        largeSharePct,
        nearThresholdCount,
        largeFailedCount,
        largeFailureRatePct,
        pendingSettlementLargeCount,
        projectedMdr,
        anonymizedLargeSamples
    );
  }

  private boolean isUpi(Transaction t) {
    return "UPI".equalsIgnoreCase(t.getPaymentMethod())
        || (t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).contains("UPI"));
  }

  private boolean isConsumerOutgoing(Transaction t) {
    return t.getPaymentChannel() != null && t.getPaymentChannel().toUpperCase(Locale.ROOT).endsWith("_SENT");
  }

  private MerchantUser loadUser(String ownerSub) {
    return userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated merchant user not found."));
  }

  private String truncate(String val, int max) {
    return val.length() <= max ? val : val.substring(0, max);
  }

  private record AnonymizedTelemetry(
      long totalCollectionTransactions,
      long successfulUpiCount,
      BigDecimal monthlyUpiVolume,
      boolean eligibleAbove1L,
      long largeUpiCount,
      BigDecimal largeUpiVolume,
      double largeUpiSharePct,
      long nearThreshold1800to2000Count,
      long largeUpiFailedCount,
      double largeUpiFailureRatePct,
      long pendingSettlementLargeCount,
      BigDecimal projectedMdrCost,
      List<String> anonymizedLargeTicketSamples
  ) {
    Map<String, Object> toPromptMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("totalCollectionTransactions", totalCollectionTransactions);
      map.put("successfulUpiCount", successfulUpiCount);
      map.put("monthlyUpiVolumeInr", monthlyUpiVolume);
      map.put("eligibleAbove1LakhThreshold", eligibleAbove1L);
      map.put("largeUpiCountOver2000", largeUpiCount);
      map.put("largeUpiVolumeOver2000Inr", largeUpiVolume);
      map.put("largeUpiSharePct", largeUpiSharePct);
      map.put("nearThreshold1800To2000ClusterCount", nearThreshold1800to2000Count);
      map.put("largeUpiFailedCount", largeUpiFailedCount);
      map.put("largeUpiFailureRatePct", largeUpiFailureRatePct);
      map.put("pendingSettlementLargeUpiCount", pendingSettlementLargeCount);
      map.put("projectedScenarioMdrAt0_30PctInr", projectedMdrCost);
      map.put("anonymizedLargeTicketSamples", anonymizedLargeTicketSamples);
      return map;
    }
  }
}
