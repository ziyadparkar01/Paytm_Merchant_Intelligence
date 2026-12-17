package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.RecommendationIntervention;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface RecommendationInterventionRepository
    extends JpaRepository<RecommendationIntervention, Long> {

  Optional<RecommendationIntervention> findByRecommendationIdAndOwnerSub(
      Long recommendationId, String ownerSub);

  @Transactional
  long deleteByMerchantId(String merchantId);
}
