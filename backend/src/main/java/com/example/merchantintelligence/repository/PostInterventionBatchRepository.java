package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.PostInterventionBatch;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface PostInterventionBatchRepository
    extends JpaRepository<PostInterventionBatch, Long> {

  Optional<PostInterventionBatch> findByBatchIdAndOwnerSub(String batchId, String ownerSub);

  Optional<PostInterventionBatch> findFirstByRecommendationIdAndOwnerSubOrderByUploadedAtDesc(
      Long recommendationId, String ownerSub);

  boolean existsByRecommendationIdAndContentSha256(Long recommendationId, String contentSha256);

  List<PostInterventionBatch> findByRecommendationIdAndOwnerSubOrderByUploadedAtDesc(
      Long recommendationId, String ownerSub);

  @Transactional
  long deleteByMerchantId(String merchantId);
}
