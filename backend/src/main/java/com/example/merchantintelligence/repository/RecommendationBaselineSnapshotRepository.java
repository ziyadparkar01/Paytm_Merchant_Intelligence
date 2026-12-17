package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.RecommendationBaselineSnapshot;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface RecommendationBaselineSnapshotRepository
    extends JpaRepository<RecommendationBaselineSnapshot, Long> {

  Optional<RecommendationBaselineSnapshot> findByRecommendationIdAndOwnerSub(
      Long recommendationId, String ownerSub);

  boolean existsByRecommendationId(Long recommendationId);

  @Transactional
  long deleteByMerchantId(String merchantId);
}
