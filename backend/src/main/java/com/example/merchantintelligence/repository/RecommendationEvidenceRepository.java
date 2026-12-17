package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.RecommendationEvidence;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JPA repository for immutable recommendation evidence snapshots, scoped by ownerSub.
 */
public interface RecommendationEvidenceRepository extends JpaRepository<RecommendationEvidence, Long> {

  Optional<RecommendationEvidence> findByRecommendationIdAndOwnerSub(Long recommendationId, String ownerSub);

  @Transactional
  long deleteByOwnerSub(String ownerSub);

  @Transactional
  long deleteByRecommendationId(Long recommendationId);
}
