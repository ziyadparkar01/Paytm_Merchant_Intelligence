package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.example.merchantintelligence.exception.InvalidLifecycleTransitionException;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class RecommendationLifecycleServiceTest {

  private static final String OWNER = "sub-1";
  private static final String ACTOR = "merchant@example.com";
  private static final String MODEL = "v2.1.0";

  @Mock
  private LifecycleAuditRepository auditRepo;

  private RecommendationLifecycleService service;

  @BeforeEach
  void setUp() {
    service = new RecommendationLifecycleService(auditRepo);
  }

  private CopilotRecommendation rec(String status) {
    CopilotRecommendation rec = new CopilotRecommendation(
        "MID-1", OWNER, true, new BigDecimal("120000.00"), 2, new BigDecimal("120000.00"),
        2, new BigDecimal("9000.00"), new BigDecimal("360.00"), "HIGH",
        "why", "UPI_EMI", "Enable UPI EMI", "rationale", "benefit",
        new BigDecimal("9000.00"), "compliant", "model", LocalDateTime.now());
    ReflectionTestUtils.setField(rec, "id", 42L);
    ReflectionTestUtils.setField(rec, "status", status);
    return rec;
  }

  @Test
  void walksPendingApprovedActivatedCompletedWithOneAuditPerStep() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_PENDING);
    LocalDateTime t0 = LocalDateTime.of(2026, 12, 1, 10, 0);

    service.transition(rec, DecisionThresholds.LifecycleTarget.APPROVE, OWNER, ACTOR,
        "approved", t0, null, MODEL);
    assertThat(rec.getStatus()).isEqualTo(CopilotRecommendation.STATUS_APPROVED);

    service.transition(rec, DecisionThresholds.LifecycleTarget.ACTIVATE, OWNER, ACTOR,
        "activated", t0.plusMinutes(1), null, MODEL);
    assertThat(rec.getStatus()).isEqualTo(CopilotRecommendation.STATUS_ACTIVATED);

    service.transition(rec, DecisionThresholds.LifecycleTarget.COMPLETE, OWNER, ACTOR,
        "completed", t0.plusMinutes(2), new BigDecimal("4500.00"), MODEL);
    assertThat(rec.getStatus()).isEqualTo(CopilotRecommendation.STATUS_COMPLETED);
    assertThat(rec.getActualMeasuredImpactInr()).isEqualByComparingTo("4500.00");

    verify(auditRepo, times(3)).save(any(LifecycleAudit.class));
  }

  @Test
  void pendingCanBeRejected() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_PENDING);

    service.transition(rec, DecisionThresholds.LifecycleTarget.REJECT, OWNER, ACTOR,
        "declined", LocalDateTime.now(), null, MODEL);

    assertThat(rec.getStatus()).isEqualTo(CopilotRecommendation.STATUS_REJECTED);
    verify(auditRepo, times(1)).save(any(LifecycleAudit.class));
  }

  @Test
  void rejectsInvalidLifecycleTransitions() {
    LocalDateTime now = LocalDateTime.now();
    assertThatThrownBy(() -> service.transition(
        rec(CopilotRecommendation.STATUS_APPROVED), DecisionThresholds.LifecycleTarget.REJECT,
        OWNER, ACTOR, "bad", now, null, MODEL))
        .isInstanceOf(InvalidLifecycleTransitionException.class);

    assertThatThrownBy(() -> service.transition(
        rec(CopilotRecommendation.STATUS_COMPLETED), DecisionThresholds.LifecycleTarget.APPROVE,
        OWNER, ACTOR, "bad", now, null, MODEL))
        .isInstanceOf(InvalidLifecycleTransitionException.class);

    assertThatThrownBy(() -> service.transition(
        rec(CopilotRecommendation.STATUS_ACTIVATED), DecisionThresholds.LifecycleTarget.REJECT,
        OWNER, ACTOR, "bad", now, null, MODEL))
        .isInstanceOf(InvalidLifecycleTransitionException.class);

    verify(auditRepo, never()).save(any(LifecycleAudit.class));
  }

  @Test
  void everyAuditCarriesActorTimestampAndModelVersion() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_PENDING);
    LocalDateTime now = LocalDateTime.of(2026, 12, 5, 9, 30);

    service.transition(rec, DecisionThresholds.LifecycleTarget.APPROVE, OWNER, ACTOR,
        "approved", now, null, MODEL);

    ArgumentCaptor<LifecycleAudit> captor = ArgumentCaptor.forClass(LifecycleAudit.class);
    verify(auditRepo).save(captor.capture());
    LifecycleAudit audit = captor.getValue();
    assertThat(audit.getRecommendationId()).isEqualTo(42L);
    assertThat(audit.getOwnerSub()).isEqualTo(OWNER);
    assertThat(audit.getFromStatus()).isEqualTo(CopilotRecommendation.STATUS_PENDING);
    assertThat(audit.getToStatus()).isEqualTo(CopilotRecommendation.STATUS_APPROVED);
    assertThat(audit.getActor()).isEqualTo(ACTOR);
    assertThat(audit.getOccurredAt()).isEqualTo(now);
    assertThat(audit.getModelVersion()).isEqualTo(MODEL);
  }

  @Test
  void transitionsNeverMutateEvidencePayloads() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_PENDING);
    String observed = "[\"observed fact A\",\"observed fact B\"]";
    String explanations = "[\"plausible explanation\"]";
    String structured = "{\"observedFacts\":[\"A\"]}";
    ReflectionTestUtils.setField(rec, "observedFactsJson", observed);
    ReflectionTestUtils.setField(rec, "possibleExplanationsJson", explanations);
    ReflectionTestUtils.setField(rec, "structuredEvidenceJson", structured);

    service.transition(rec, DecisionThresholds.LifecycleTarget.APPROVE, OWNER, ACTOR,
        "approved", LocalDateTime.now(), null, MODEL);
    service.transition(rec, DecisionThresholds.LifecycleTarget.ACTIVATE, OWNER, ACTOR,
        "activated", LocalDateTime.now(), null, MODEL);
    service.transition(rec, DecisionThresholds.LifecycleTarget.COMPLETE, OWNER, ACTOR,
        "completed", LocalDateTime.now(), BigDecimal.ZERO, MODEL);

    assertThat(rec.getObservedFactsJson()).isEqualTo(observed);
    assertThat(rec.getPossibleExplanationsJson()).isEqualTo(explanations);
    assertThat(rec.getStructuredEvidenceJson()).isEqualTo(structured);
  }

  @Test
  void activationWithMeasuredImpactPersistsTwoExplicitAudits() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_APPROVED);
    LocalDateTime now = LocalDateTime.now();

    service.transition(rec, DecisionThresholds.LifecycleTarget.ACTIVATE, OWNER, ACTOR,
        "measured activation", now, new BigDecimal("4500.00"), MODEL);

    assertThat(rec.getStatus()).isEqualTo(CopilotRecommendation.STATUS_COMPLETED);
    ArgumentCaptor<LifecycleAudit> captor = ArgumentCaptor.forClass(LifecycleAudit.class);
    verify(auditRepo, times(2)).save(captor.capture());
    List<LifecycleAudit> audits = captor.getAllValues();
    assertThat(audits).extracting(LifecycleAudit::getFromStatus)
        .containsExactly(CopilotRecommendation.STATUS_APPROVED, CopilotRecommendation.STATUS_ACTIVATED);
    assertThat(audits).extracting(LifecycleAudit::getToStatus)
        .containsExactly(CopilotRecommendation.STATUS_ACTIVATED, CopilotRecommendation.STATUS_COMPLETED);
  }

  @Test
  void deniesTransitionForWrongOwner() {
    CopilotRecommendation rec = rec(CopilotRecommendation.STATUS_PENDING);

    assertThatThrownBy(() -> service.transition(
        rec, DecisionThresholds.LifecycleTarget.APPROVE, "sub-2", ACTOR,
        "bad", LocalDateTime.now(), null, MODEL))
        .isInstanceOf(AccessDeniedException.class);

    verify(auditRepo, never()).save(any(LifecycleAudit.class));
  }
}
