package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.LifecycleAudit;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JPA repository for immutable recommendation lifecycle audit records, scoped by ownerSub.
 */
public interface LifecycleAuditRepository extends JpaRepository<LifecycleAudit, Long> {

  List<LifecycleAudit> findByRecommendationIdAndOwnerSubOrderByOccurredAtAsc(
      Long recommendationId, String ownerSub);

  @Transactional
  long deleteByOwnerSub(String ownerSub);
}
