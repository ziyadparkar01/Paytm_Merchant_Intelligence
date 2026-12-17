package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class CopilotServicePhase2Test {

  @Autowired
  private CopilotService copilotService;

  @Autowired
  private ConsentService consentService;

  @Autowired
  private MerchantUserRepository userRepo;

  @Autowired
  private TransactionRepository txRepo;

  @Autowired
  private CopilotRecommendationRepository recRepo;

  @Autowired
  private RecommendationEvidenceRepository evidenceRepo;

  @Autowired
  private LifecycleAuditRepository auditRepo;

  private MerchantUser setupUser(String sub, String mid, String email) {
    MerchantUser user = userRepo.findByGoogleSub(sub).orElseGet(() -> {
      MerchantUser u = new MerchantUser(
          sub, email, "Phase 2 Merchant", null, "Phase 2 Store", "GOOGLE",
          LocalDateTime.now(), LocalDateTime.now());
      u.switchActiveMerchant(mid, "Phase 2 Store");
      return userRepo.save(u);
    });
    consentService.grantConsent(sub, new ConsentRequest(true, true, true));
    return user;
  }

  private void saveLedger(String mid, LocalDateTime now) {
    List<Transaction> txs = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      boolean failed = i == 4 || i == 9;
      BigDecimal amount = BigDecimal.valueOf(3000 + i * 500);
      txs.add(new Transaction(
          mid, mid + "-P2S-" + i, "Buyer-" + i, "UPI", "PAYTM_UPI_QR", amount, BigDecimal.ZERO,
          failed ? BigDecimal.ZERO : amount,
          failed ? "FAILED" : "SUCCESS", failed ? "UPI_LIMIT_EXCEEDED" : null,
          failed ? "NOT_APPLICABLE" : "SETTLED", failed ? null : "SET-P2S-" + i,
          now.minusDays(20 - i), failed ? null : now.minusDays(19 - i)));
    }
    txRepo.saveAll(txs);
  }

  @Test
  void emptyLedgerPersistsInsufficientDataInsteadOfBadRequest() {
    String sub = "PHASE2-SERVICE-EMPTY";
    setupUser(sub, "USER_phase2_empty", "phase2-empty@test.local");

    CopilotRecommendationResponse response = copilotService.analyzeAndRecommend(sub);

    assertThat(response.status()).isEqualTo(CopilotRecommendation.STATUS_PENDING);
    assertThat(response.recommendedAction()).isEqualTo("INSUFFICIENT_DATA");
    assertThat(response.riskLevel()).isEqualTo("LOW");
    assertThat(response.projectedRetainedMonthlyInr()).isEqualByComparingTo("0.00");
    assertThat(response.supportingEvidence()).isNotBlank();
    assertThat(response.largeUpiExposureInr()).isEqualByComparingTo("0.00");
    assertThat(recRepo.findByIdAndOwnerSub(response.id(), sub)).isPresent();
  }

  @Test
  void analyzeWritesEvidenceAndInitialAuditRow() {
    String sub = "PHASE2-SERVICE-EVIDENCE";
    String mid = "USER_phase2_evidence";
    String email = "phase2-evidence@test.local";
    setupUser(sub, mid, email);
    saveLedger(mid, LocalDateTime.now());

    CopilotRecommendationResponse response = copilotService.analyzeAndRecommend(sub);

    assertThat(evidenceRepo.findByRecommendationIdAndOwnerSub(response.id(), sub)).isPresent();
    List<LifecycleAudit> audits = auditRepo.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(
        response.id(), sub);
    assertThat(audits).isNotEmpty();
    assertThat(audits.get(0).getFromStatus()).isNull();
    assertThat(audits.get(0).getToStatus()).isEqualTo(CopilotRecommendation.STATUS_PENDING);
    assertThat(audits.get(0).getActor()).isEqualTo(email);
    assertThat(audits.get(0).getModelVersion()).isNotNull();
  }

  @Test
  void listRecommendationsIsOwnerScoped() {
    String subA = "PHASE2-SERVICE-LIST-A";
    String subB = "PHASE2-SERVICE-LIST-B";
    setupUser(subA, "USER_phase2_list_a", "phase2-list-a@test.local");
    setupUser(subB, "USER_phase2_list_b", "phase2-list-b@test.local");
    saveLedger("USER_phase2_list_a", LocalDateTime.now());
    saveLedger("USER_phase2_list_b", LocalDateTime.now());
    copilotService.analyzeAndRecommend(subA);
    copilotService.analyzeAndRecommend(subB);

    assertThat(copilotService.listRecommendations(subA))
        .allSatisfy(rec -> assertThat(rec.merchantId()).isEqualTo("USER_phase2_list_a"));
    assertThat(copilotService.listRecommendations(subB))
        .allSatisfy(rec -> assertThat(rec.merchantId()).isEqualTo("USER_phase2_list_b"));
    assertThat(copilotService.listRecommendations(subA)).isNotEmpty();
  }

  @Test
  void exposureExcludesFailedLargeUpiAndAtRiskCountsFailedOnly() {
    String sub = "PHASE2-SERVICE-EXPOSURE";
    String mid = "USER_phase2_exposure";
    setupUser(sub, mid, "phase2-exposure@test.local");
    LocalDateTime now = LocalDateTime.now();
    txRepo.saveAll(List.of(
        new Transaction(mid, "EX-1", "Buyer-1", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("5000.00"), BigDecimal.ZERO, new BigDecimal("5000.00"),
            "SUCCESS", null, "SETTLED", "SET-EX-1", now.minusDays(10), now.minusDays(9)),
        new Transaction(mid, "EX-2", "Buyer-2", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("7000.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "UPI_LIMIT_EXCEEDED", "NOT_APPLICABLE", null, now.minusDays(8), null),
        new Transaction(mid, "EX-3", "Buyer-3", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("2500.00"), BigDecimal.ZERO, new BigDecimal("2500.00"),
            "SUCCESS", null, "SETTLED", "SET-EX-3", now.minusDays(6), now.minusDays(5))
    ));

    CopilotRecommendationResponse response = copilotService.analyzeAndRecommend(sub);
    CopilotRecommendation saved = recRepo.findByIdAndOwnerSub(response.id(), sub).orElseThrow();

    assertThat(saved.getLargeUpiExposureInr()).isEqualByComparingTo("7500.00");
    assertThat(saved.getAtRiskCount()).isEqualTo(1);
    assertThat(saved.getAtRiskVolume()).isEqualByComparingTo("7000.00");
    assertThat(response.largeUpiExposureInr()).isEqualByComparingTo("7500.00");
  }
}
