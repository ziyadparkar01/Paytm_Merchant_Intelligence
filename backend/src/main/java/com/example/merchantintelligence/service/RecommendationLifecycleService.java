package com.example.merchantintelligence.service;

import com.example.merchantintelligence.exception.InvalidLifecycleTransitionException;
import com.example.merchantintelligence.dto.MerchantIntelligencePayload.LifecycleTransition;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.LifecycleAudit;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Owns the single, audited recommendation lifecycle state machine. Every accepted transition is
 * recorded both in the legacy {@code transition_history_json} column (for backwards compatibility)
 * and as an immutable {@link LifecycleAudit} row. Evidence, observed facts and explanation payloads
 * are never mutated here.
 */
@Service
public class RecommendationLifecycleService {

  private static final ObjectMapper JSON = new ObjectMapper()
      .findAndRegisterModules()
      .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  private final LifecycleAuditRepository auditRepo;

  @Autowired
  public RecommendationLifecycleService(LifecycleAuditRepository auditRepo) {
    this.auditRepo = auditRepo;
  }

  /**
   * No-argument constructor retained so legacy, non-Spring callers can still apply the state
   * machine; audit persistence is skipped when no repository is available.
   */
  public RecommendationLifecycleService() {
    this(null);
  }

  public CopilotRecommendation transition(
      CopilotRecommendation rec,
      DecisionThresholds.LifecycleTarget target,
      String ownerSub,
      String actor,
      String note,
      LocalDateTime now,
      BigDecimal measuredImpact,
      String modelVersion) {
    if (rec == null) {
      throw new InvalidLifecycleTransitionException(null, null, DecisionThresholds.targetStatus(target));
    }
    String targetStatus = DecisionThresholds.targetStatus(target);
    String fromStatus = rec.getStatus();
    if (!DecisionThresholds.isAllowed(fromStatus, targetStatus)) {
      throw new InvalidLifecycleTransitionException(rec.getId(), fromStatus, targetStatus);
    }
    if (!Objects.equals(ownerSub, rec.getOwnerSub())) {
      throw new AccessDeniedException("Recommendation lifecycle is scoped to its owning merchant.");
    }

    switch (target) {
      case APPROVE -> {
        String history = appendHistory(rec, fromStatus, targetStatus, now, actor, note);
        rec.approve(note, now, actor, history);
        persistAudit(rec, ownerSub, fromStatus, targetStatus, now, actor, note, modelVersion);
      }
      case REJECT -> {
        String history = appendHistory(rec, fromStatus, targetStatus, now, actor, note);
        rec.reject(note, now, actor, history);
        persistAudit(rec, ownerSub, fromStatus, targetStatus, now, actor, note, modelVersion);
      }
      case ACTIVATE -> {
        if (measuredImpact != null) {
          // Post-decision transactions are available: perform both steps explicitly instead of
          // jumping straight from APPROVED to COMPLETED.
          String stepOneHistory = appendHistory(
              rec, CopilotRecommendation.STATUS_APPROVED, CopilotRecommendation.STATUS_ACTIVATED,
              now, actor, note);
          rec.activateSimulated(note, now, actor, stepOneHistory);
          persistAudit(rec, ownerSub, CopilotRecommendation.STATUS_APPROVED,
              CopilotRecommendation.STATUS_ACTIVATED, now, actor, note, modelVersion);

          String stepTwoHistory = appendHistory(
              rec, CopilotRecommendation.STATUS_ACTIVATED, CopilotRecommendation.STATUS_COMPLETED,
              now, actor, note);
          rec.completeWithMeasuredImpact(measuredImpact, note, now, actor, stepTwoHistory);
          persistAudit(rec, ownerSub, CopilotRecommendation.STATUS_ACTIVATED,
              CopilotRecommendation.STATUS_COMPLETED, now, actor, note, modelVersion);
        } else {
          String history = appendHistory(
              rec, fromStatus, CopilotRecommendation.STATUS_ACTIVATED, now, actor, note);
          rec.activateSimulated(note, now, actor, history);
          persistAudit(rec, ownerSub, fromStatus, CopilotRecommendation.STATUS_ACTIVATED,
              now, actor, note, modelVersion);
        }
      }
      case COMPLETE -> {
        BigDecimal impact = measuredImpact != null
            ? measuredImpact
            : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        String history = appendHistory(rec, fromStatus, targetStatus, now, actor, note);
        rec.completeWithMeasuredImpact(impact, note, now, actor, history);
        persistAudit(rec, ownerSub, fromStatus, targetStatus, now, actor, note, modelVersion);
      }
    }
    return rec;
  }

  public void recordInitial(
      CopilotRecommendation rec,
      String ownerSub,
      String actor,
      String note,
      LocalDateTime now,
      String modelVersion) {
    if (rec == null) {
      return;
    }
    persistAudit(rec, ownerSub, null, CopilotRecommendation.STATUS_PENDING, now, actor, note, modelVersion);
  }

  public List<LifecycleAudit> auditsFor(Long recommendationId, String ownerSub) {
    if (auditRepo == null || recommendationId == null) {
      return List.of();
    }
    return auditRepo.findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(recommendationId, ownerSub);
  }

  private void persistAudit(
      CopilotRecommendation rec,
      String ownerSub,
      String fromStatus,
      String toStatus,
      LocalDateTime now,
      String actor,
      String note,
      String modelVersion) {
    if (auditRepo == null || rec.getId() == null) {
      return;
    }
    auditRepo.save(new LifecycleAudit(
        rec.getId(), ownerSub, fromStatus, toStatus, now, actor, note, modelVersion));
  }

  private String appendHistory(
      CopilotRecommendation rec,
      String fromStatus,
      String toStatus,
      LocalDateTime now,
      String actor,
      String note) {
    List<LifecycleTransition> history = new ArrayList<>();
    String existing = rec.getTransitionHistoryJson();
    if (existing != null && !existing.isBlank()) {
      try {
        List<LifecycleTransition> parsed = JSON.readValue(existing, new TypeReference<>() {});
        if (parsed != null) {
          history.addAll(parsed);
        }
      } catch (Exception ex) {
        // Explicit fallback: keep the unreadable payload as a history note rather than dropping it.
        history.add(new LifecycleTransition(
            null, rec.getStatus(), rec.getCreatedAt(), rec.getOwnerSub(),
            "Preserved unparsable prior transition history: " + truncate(existing, 400)));
      }
    }
    history.add(new LifecycleTransition(fromStatus, toStatus, now, actor, note));
    return toJson(history);
  }

  private String toJson(Object value) {
    try {
      return JSON.writeValueAsString(value);
    } catch (Exception ex) {
      return "[]";
    }
  }

  private String truncate(String value, int maxLen) {
    if (value == null || value.length() <= maxLen) {
      return value;
    }
    return value.substring(0, maxLen);
  }
}
