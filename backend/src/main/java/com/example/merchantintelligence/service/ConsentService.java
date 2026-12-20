package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.dto.ConsentStatusResponse;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantConsent;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.MerchantConsentRepository;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.PostInterventionBatchRepository;
import com.example.merchantintelligence.repository.RecommendationBaselineSnapshotRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.repository.RecommendationImpactMeasurementRepository;
import com.example.merchantintelligence.repository.RecommendationInterventionRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages explicit, revocable DPDP consent and right-to-erasure for merchant transaction workspaces.
 */
@Service
public class ConsentService {

  private static final String PRIVACY_NOTICE =
      "Under the Digital Personal Data Protection (DPDP) Act, your uploaded payment ledger is stored "
          + "isolated in your private workspace and only anonymized aggregate/bucket telemetry (never "
          + "raw customer names or VPAs) is sent to the AI Copilot. You may withdraw consent and erase "
          + "all workspace data at any time.";

  private final MerchantConsentRepository consentRepo;
  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final CopilotRecommendationRepository recRepo;
  private final RecommendationEvidenceRepository evidenceRepo;
  private final LifecycleAuditRepository auditRepo;
  private final RecommendationImpactMeasurementRepository impactRepo;
  private final PostInterventionBatchRepository postBatchRepo;
  private final RecommendationInterventionRepository interventionRepo;
  private final RecommendationBaselineSnapshotRepository baselineRepo;

  public ConsentService(
      MerchantConsentRepository consentRepo,
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo) {
    this(consentRepo, userRepo, txRepo, recRepo, null, null, null, null, null, null);
  }

  public ConsentService(
      MerchantConsentRepository consentRepo,
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      RecommendationEvidenceRepository evidenceRepo,
      LifecycleAuditRepository auditRepo) {
    this(consentRepo, userRepo, txRepo, recRepo, evidenceRepo, auditRepo, null, null, null, null);
  }

  @Autowired
  public ConsentService(
      MerchantConsentRepository consentRepo,
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      RecommendationEvidenceRepository evidenceRepo,
      LifecycleAuditRepository auditRepo,
      RecommendationImpactMeasurementRepository impactRepo,
      PostInterventionBatchRepository postBatchRepo,
      RecommendationInterventionRepository interventionRepo,
      RecommendationBaselineSnapshotRepository baselineRepo) {
    this.consentRepo = consentRepo;
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.recRepo = recRepo;
    this.evidenceRepo = evidenceRepo;
    this.auditRepo = auditRepo;
    this.impactRepo = impactRepo;
    this.postBatchRepo = postBatchRepo;
    this.interventionRepo = interventionRepo;
    this.baselineRepo = baselineRepo;
  }

  public ConsentStatusResponse getStatus(String ownerSub) {
    return consentRepo.findByOwnerSub(ownerSub)
        .map(this::toResponse)
        .orElseGet(() -> new ConsentStatusResponse(
            false,
            MerchantConsent.CURRENT_VERSION,
            false,
            false,
            false,
            null,
            null,
            PRIVACY_NOTICE
        ));
  }

  public boolean hasActiveConsent(String ownerSub) {
    if (ownerSub == null || ownerSub.isBlank()) {
      return false;
    }
    return consentRepo.findByOwnerSub(ownerSub)
        .map(MerchantConsent::isActive)
        .orElse(false);
  }

  public void requireActiveConsent(String ownerSub) {
    if (!hasActiveConsent(ownerSub)) {
      throw new AccessDeniedException(
          "DPDP consent is required before uploading transactions or running AI Copilot analysis.");
    }
  }

  public ConsentStatusResponse grantConsent(String ownerSub, ConsentRequest req) {
    if (req == null
        || !req.transactionAnalysisAllowed()
        || !req.anonymizedAiProcessingAllowed()
        || !req.actionRecommendationsAllowed()) {
      throw new IllegalArgumentException(
          "All three DPDP purpose consents (ledger analysis, anonymized AI telemetry, and merchant action recommendations) must be accepted.");
    }

    LocalDateTime now = LocalDateTime.now();
    MerchantConsent consent = consentRepo.findByOwnerSub(ownerSub)
        .orElseGet(() -> new MerchantConsent(
            ownerSub,
            MerchantConsent.CURRENT_VERSION,
            true,
            true,
            true,
            now
        ));
    consent.grant(
        MerchantConsent.CURRENT_VERSION,
        req.transactionAnalysisAllowed(),
        req.anonymizedAiProcessingAllowed(),
        req.actionRecommendationsAllowed(),
        now
    );
    return toResponse(consentRepo.save(consent));
  }

  @Transactional
  public Map<String, Object> withdrawConsentAndErase(String ownerSub) {
    LocalDateTime now = LocalDateTime.now();
    consentRepo.findByOwnerSub(ownerSub).ifPresent(consent -> {
      consent.revoke(now);
      consentRepo.save(consent);
    });

    long deletedTxns = 0;
    long deletedRecs = 0;
    Set<String> merchantIds = collectOwnedMerchantIds(ownerSub);
    for (String mid : merchantIds) {
      if (impactRepo != null) impactRepo.deleteByMerchantId(mid);
      if (postBatchRepo != null) postBatchRepo.deleteByMerchantId(mid);
      if (interventionRepo != null) interventionRepo.deleteByMerchantId(mid);
      if (baselineRepo != null) baselineRepo.deleteByMerchantId(mid);
      deletedTxns += txRepo.deleteByMerchantId(mid);
      deletedRecs += recRepo.deleteByMerchantId(mid);
    }

    // DPDP erasure must also remove the new append-only evidence and audit projections.
    if (evidenceRepo != null) {
      evidenceRepo.deleteByOwnerSub(ownerSub);
    }
    if (auditRepo != null) {
      auditRepo.deleteByOwnerSub(ownerSub);
    }

    return Map.of(
        "revoked", true,
        "deletedTransactions", deletedTxns,
        "deletedRecommendations", deletedRecs,
        "message", "DPDP consent withdrawn and workspace data permanently deleted."
    );
  }

  private Set<String> collectOwnedMerchantIds(String ownerSub) {
    Set<String> merchantIds = new LinkedHashSet<>();
    if (ownerSub == null || ownerSub.isBlank()) {
      return merchantIds;
    }

    MerchantUser user = userRepo.findByGoogleSub(ownerSub).orElse(null);
    if (user != null) {
      addIfOwnedNonDemo(merchantIds, user.getActiveMerchantId());
    }

    addIfOwnedNonDemo(merchantIds, AuthService.privateWorkspaceId(ownerSub));

    List<CopilotRecommendation> ownedRecs = recRepo.findByOwnerSub(ownerSub);
    if (ownedRecs != null) {
      for (CopilotRecommendation rec : ownedRecs) {
        if (rec != null) {
          addIfOwnedNonDemo(merchantIds, rec.getMerchantId());
        }
      }
    }
    return merchantIds;
  }

  private void addIfOwnedNonDemo(Set<String> merchantIds, String mid) {
    if (mid == null || mid.isBlank()) {
      return;
    }
    String trimmed = mid.trim();
    if (!Transaction.DEFAULT_DEMO_MERCHANT_ID.equalsIgnoreCase(trimmed)) {
      merchantIds.add(trimmed);
    }
  }

  private ConsentStatusResponse toResponse(MerchantConsent c) {
    return new ConsentStatusResponse(
        c.isActive(),
        c.getConsentVersion(),
        c.isTransactionAnalysisAllowed(),
        c.isAnonymizedAiProcessingAllowed(),
        c.isActionRecommendationsAllowed(),
        c.getGrantedAt(),
        c.getRevokedAt(),
        PRIVACY_NOTICE
    );
  }
}
