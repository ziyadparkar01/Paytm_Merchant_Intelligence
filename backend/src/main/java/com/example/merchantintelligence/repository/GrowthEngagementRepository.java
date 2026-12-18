package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.GrowthEngagement;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GrowthEngagementRepository extends JpaRepository<GrowthEngagement, Long> {
  Optional<GrowthEngagement> findByMerchantIdAndOwnerSub(String merchantId, String ownerSub);

  List<GrowthEngagement> findByOwnerSubOrderByUpdatedAtDesc(String ownerSub);
}
