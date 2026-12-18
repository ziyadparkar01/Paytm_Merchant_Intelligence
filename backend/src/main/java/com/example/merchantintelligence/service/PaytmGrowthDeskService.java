package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.PaymentMixPayload.PaymentMixReport;
import com.example.merchantintelligence.model.GrowthEngagement;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.GrowthEngagementRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantGrowthDecisionEngine.GrowthDecisionResult;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paytm Growth Desk service with server-side internal role enforcement.
 * Internal growth/admin users can inspect authorized workspaces; standard users are strictly
 * restricted to their own isolated SYNTH_ demonstration workspaces (never real merchant data of others).
 */
@Service
public class PaytmGrowthDeskService {

  private static final Set<String> VALID_STATUSES = Set.of(
      GrowthEngagement.STATUS_REVIEWED,
      GrowthEngagement.STATUS_ENGAGEMENT_PLANNED,
      GrowthEngagement.STATUS_MERCHANT_INTERESTED,
      GrowthEngagement.STATUS_APPROVED,
      GrowthEngagement.STATUS_ACTIVATED,
      GrowthEngagement.STATUS_DECLINED
  );

  public record GrowthDeskMerchantRow(
      String merchantId,
      String merchantCategory,
      String volumeBand,
      BigDecimal eligibleVolumeInr,
      Double paytmSharePct,
      double providerCoveragePct,
      String topFlow,
      String merchantSegment,
      double opportunityProbability,
      String opportunityClass,
      String productFit,
      String reliability,
      String engagementStatus,
      String suggestedEngagement,
      List<String> dataLimitations,
      boolean syntheticWorkspace
  ) {
  }

  public record GrowthDeskOverview(
      boolean internalRoleAuthorized,
      String scopeNotice,
      int totalMerchants,
      int highPriorityCount,
      List<GrowthDeskMerchantRow> merchants
  ) {
  }

  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final PaymentMixAnalyticsService paymentMixService;
  private final MerchantGrowthDecisionEngine decisionEngine;
  private final GrowthEngagementRepository engagementRepo;
  private final ConsentService consentService;
  private final String adminEmail;

  public PaytmGrowthDeskService(
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      PaymentMixAnalyticsService paymentMixService,
      MerchantGrowthDecisionEngine decisionEngine,
      GrowthEngagementRepository engagementRepo,
      ConsentService consentService,
      @Value("${app.admin.email:ziyadparkar01@gmail.com}") String adminEmail) {
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.paymentMixService = paymentMixService;
    this.decisionEngine = decisionEngine;
    this.engagementRepo = engagementRepo;
    this.consentService = consentService;
    this.adminEmail = adminEmail == null ? "" : adminEmail.trim().toLowerCase(Locale.ROOT);
  }

  public GrowthDeskOverview listOpportunities(
      String actorSub,
      String categoryFilter,
      String segmentFilter,
      String opportunityFilter,
      String engagementFilter) {
    consentService.requireActiveConsent(actorSub);
    MerchantUser actor = userRepo.findByGoogleSub(actorSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    boolean isInternal = isInternalAdmin(actor);

    List<String> targetMids = new ArrayList<>();
    String activeMid = actor.getActiveMerchantId();
    if (isInternal) {
      if (activeMid != null && !activeMid.isBlank()) targetMids.add(activeMid);
      userRepo.findAll().stream()
          .map(MerchantUser::getActiveMerchantId)
          .filter(m -> m != null && !m.isBlank() && !targetMids.contains(m))
          .forEach(targetMids::add);
    } else {
      // Non-internal users can ONLY view their own SYNTH_ workspace in the Growth Desk
      if (activeMid != null && activeMid.startsWith("SYNTH_")) {
        targetMids.add(activeMid);
      }
    }

    Map<String, GrowthEngagement> engagementByMid = engagementRepo
        .findByOwnerSubOrderByUpdatedAtDesc(actorSub).stream()
        .collect(Collectors.toMap(GrowthEngagement::getMerchantId, e -> e, (a, b) -> a));

    List<GrowthDeskMerchantRow> rows = new ArrayList<>();
    int highPriority = 0;

    for (String mid : targetMids) {
      List<Transaction> txns = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid);
      if (txns.isEmpty()) continue;

      PaymentMixReport mix = paymentMixService.analyzeTransactions(mid, txns);
      GrowthDecisionResult decision = decisionEngine.evaluate(actorSub, mid, txns);
      String category = txns.stream()
          .map(Transaction::getMerchantCategory)
          .filter(c -> c != null && !c.isBlank())
          .findFirst().orElse("UNCLASSIFIED");
      String topFlow = mix.paymentFlows().isEmpty() ? "UNKNOWN" : mix.paymentFlows().get(0).paymentFlow();
      String band = volumeBand(mix.eligibleValueInr());
      GrowthEngagement eng = engagementByMid.get(mid);
      String engStatus = eng != null ? eng.getEngagementStatus() : "NOT_REVIEWED";

      if (matchesFilter(category, categoryFilter)
          && matchesFilter(decision.merchantSegment(), segmentFilter)
          && matchesFilter(decision.selectedOpportunity(), opportunityFilter)
          && matchesFilter(engStatus, engagementFilter)) {
        if ("VALID".equals(decision.predictionReliability())
            && !Set.of("INSUFFICIENT_DATA", "NO_ACTION_REQUIRED").contains(decision.selectedOpportunity())
            && (decision.opportunityProbability() >= 0.65 || "PAYMENT_SHARE_GROWTH".equals(decision.selectedOpportunity()))) {
          highPriority++;
        }
        rows.add(new GrowthDeskMerchantRow(
            mid,
            category,
            band,
            mix.eligibleValueInr(),
            mix.paytmPaymentSharePct(),
            mix.providerValueCoveragePct(),
            topFlow,
            decision.merchantSegment(),
            decision.opportunityProbability(),
            decision.selectedOpportunity(),
            decision.productFit(),
            decision.predictionReliability(),
            engStatus,
            decision.suggestedNextAction(),
            decision.limitations(),
            mid.startsWith("SYNTH_")
        ));
      }
    }

    String scopeNotice = isInternal
        ? "Internal Paytm Growth role verified (" + actor.getEmail() + ")."
        : "Standard user scope: restricted to your isolated synthetic demonstration workspace only.";
    return new GrowthDeskOverview(isInternal, scopeNotice, rows.size(), highPriority, rows);
  }

  @Transactional
  public GrowthEngagement recordEngagement(
      String actorSub,
      String merchantId,
      String opportunityClass,
      String productFit,
      String engagementStatus,
      String actionPlan,
      String notes) {
    consentService.requireActiveConsent(actorSub);
    MerchantUser actor = userRepo.findByGoogleSub(actorSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    boolean isInternal = isInternalAdmin(actor);
    if (!isInternal && (merchantId == null || !merchantId.startsWith("SYNTH_")
        || !merchantId.equals(actor.getActiveMerchantId()))) {
      throw new AccessDeniedException(
          "Internal Paytm Growth role required to manage non-synthetic merchant engagements.");
    }
    String normStatus = engagementStatus == null ? "" : engagementStatus.trim().toUpperCase(Locale.ROOT);
    if (!VALID_STATUSES.contains(normStatus)) {
      throw new IllegalArgumentException("Unsupported engagement status: " + engagementStatus);
    }
    List<Transaction> transactions = txRepo.findByMerchantIdOrderByTransactionTimeDesc(merchantId);
    if (transactions.isEmpty()) {
      throw new IllegalArgumentException("Merchant has no uploaded transactions to review.");
    }
    if (Set.of(GrowthEngagement.STATUS_APPROVED, GrowthEngagement.STATUS_ACTIVATED).contains(normStatus)) {
      GrowthDecisionResult decision = decisionEngine.evaluate(actorSub, merchantId, transactions);
      if (!"VALID".equals(decision.predictionReliability())
          || Set.of("INSUFFICIENT_DATA", "NO_ACTION_REQUIRED").contains(decision.selectedOpportunity())) {
        throw new IllegalStateException("This merchant has no reliable product action to approve. Review the data and rerun analysis first.");
      }
    }

    LocalDateTime now = LocalDateTime.now();
    GrowthEngagement entity = engagementRepo.findByMerchantIdAndOwnerSub(merchantId, actorSub)
        .orElseGet(() -> new GrowthEngagement(
            merchantId, actorSub,
            safeStr(opportunityClass, "UNSPECIFIED"),
            safeStr(productFit, "UNSPECIFIED"),
            normStatus, actionPlan, notes, actor.getEmail(), now));
    entity.update(
        safeStr(opportunityClass, entity.getOpportunityClass()),
        safeStr(productFit, entity.getProductFit()),
        normStatus, actionPlan, notes, actor.getEmail(), now);
    return engagementRepo.save(entity);
  }

  private boolean isInternalAdmin(MerchantUser actor) {
    return actor.getEmail() != null
        && !adminEmail.isBlank()
        && actor.getEmail().trim().toLowerCase(Locale.ROOT).equals(adminEmail);
  }

  private boolean matchesFilter(String actual, String filter) {
    if (filter == null || filter.isBlank() || "ALL".equalsIgnoreCase(filter)) return true;
    return actual != null && actual.equalsIgnoreCase(filter.trim());
  }

  private String volumeBand(BigDecimal vol) {
    if (vol == null) return "LOW";
    if (vol.compareTo(new BigDecimal("100000")) >= 0) return "HIGH (>= ₹1L)";
    if (vol.compareTo(new BigDecimal("25000")) >= 0) return "MEDIUM (₹25k–₹1L)";
    return "EMERGING (< ₹25k)";
  }

  private String safeStr(String val, String fallback) {
    return (val == null || val.isBlank()) ? fallback : val.trim();
  }
}
