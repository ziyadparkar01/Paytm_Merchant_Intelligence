package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.model.RecommendationEvidence;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.example.merchantintelligence.repository.MerchantConsentRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@ActiveProfiles("test")
class RecommendationEvidencePersistenceTest {

  private static final String OWNER = "evidence-owner-sub";
  private static final Long REC_ID = 7001L;

  @Autowired
  private RecommendationEvidenceRepository evidenceRepo;

  @Autowired
  private LifecycleAuditRepository auditRepo;

  @Autowired
  private MerchantConsentRepository consentRepo;

  @Autowired
  private MerchantUserRepository userRepo;

  @Autowired
  private TransactionRepository txRepo;

  @Autowired
  private CopilotRecommendationRepository recRepo;

  private RecommendationEvidence evidence(String ownerSub) {
    return new RecommendationEvidence(
        REC_ID, ownerSub, "MID-1", "v2.1.0", "VALID", "GOOD",
        "[{\"metricKey\":\"largeUpiExposureInr\"}]", "{\"structuredEvidence\":{}}",
        LocalDateTime.of(2026, 12, 1, 12, 0));
  }

  @Test
  void savesAndFindsEvidenceByRecommendationIdAndOwnerSub() {
    evidenceRepo.save(evidence(OWNER));

    assertThat(evidenceRepo.findByRecommendationIdAndOwnerSub(REC_ID, OWNER)).isPresent();
    assertThat(evidenceRepo.findByRecommendationIdAndOwnerSub(REC_ID, "other-owner")).isEmpty();
  }

  @Test
  void evidenceAndAuditEntitiesAreImmutableNoSetters() {
    assertThat(Arrays.stream(RecommendationEvidence.class.getDeclaredMethods())
        .map(Method::getName)
        .filter(name -> name.startsWith("set"))).isEmpty();
    assertThat(Arrays.stream(LifecycleAudit.class.getDeclaredMethods())
        .map(Method::getName)
        .filter(name -> name.startsWith("set"))).isEmpty();
  }

  @Test
  void consentWithdrawalErasesEvidenceAndAuditRowsForOwner() {
    evidenceRepo.save(evidence(OWNER));
    evidenceRepo.save(evidence("other-owner"));
    auditRepo.save(new LifecycleAudit(
        REC_ID, OWNER, null, "PENDING_APPROVAL", LocalDateTime.now(),
        "merchant@example.com", "created", "v2.1.0"));
    auditRepo.save(new LifecycleAudit(
        REC_ID, "other-owner", null, "PENDING_APPROVAL", LocalDateTime.now(),
        "other@example.com", "created", "v2.1.0"));

    ConsentService consentService = new ConsentService(
        consentRepo, userRepo, txRepo, recRepo, evidenceRepo, auditRepo);
    consentService.grantConsent(OWNER, new ConsentRequest(true, true, true));
    consentService.withdrawConsentAndErase(OWNER);

    assertThat(evidenceRepo.findByRecommendationIdAndOwnerSub(REC_ID, OWNER)).isEmpty();
    assertThat(auditRepo.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(REC_ID, OWNER)).isEmpty();
    // Other tenants' projections are untouched.
    assertThat(evidenceRepo.findByRecommendationIdAndOwnerSub(REC_ID, "other-owner")).isPresent();
    assertThat(auditRepo.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(
        REC_ID, "other-owner")).hasSize(1);
  }
}
