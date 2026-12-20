package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.CopilotRecommendation;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

/**
 * JPA repository for merchant AI Copilot risk detections and human-approved actions.
 */
public interface CopilotRecommendationRepository extends JpaRepository<CopilotRecommendation, Long> {

  List<CopilotRecommendation> findByOwnerSub(String ownerSub);

  List<CopilotRecommendation> findByMerchantIdOrderByCreatedAtDesc(String merchantId);

  List<CopilotRecommendation> findByMerchantIdAndOwnerSubOrderByCreatedAtDesc(
      String merchantId, String ownerSub);

  Optional<CopilotRecommendation> findByIdAndOwnerSub(Long id, String ownerSub);

  @Transactional
  long deleteByMerchantId(String merchantId);
}
