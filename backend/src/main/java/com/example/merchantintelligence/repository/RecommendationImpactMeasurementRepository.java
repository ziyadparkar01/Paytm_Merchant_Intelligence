package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.RecommendationImpactMeasurement;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface RecommendationImpactMeasurementRepository
    extends JpaRepository<RecommendationImpactMeasurement, Long> {

  Optional<RecommendationImpactMeasurement> findFirstByRecommendationIdAndOwnerSubAndPostBatchIdOrderByMeasuredAtDescIdDesc(
      Long recommendationId, String ownerSub, String postBatchId);

  List<RecommendationImpactMeasurement> findByMerchantIdAndOwnerSubOrderByMeasuredAtDesc(
      String merchantId, String ownerSub);

  @Transactional
  long deleteByMerchantId(String merchantId);
}
