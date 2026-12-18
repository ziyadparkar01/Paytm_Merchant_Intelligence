package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.MdrRateCard;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MdrRateCardRepository extends JpaRepository<MdrRateCard, Long> {
  List<MdrRateCard> findByOwnerSubOrderByCreatedAtDesc(String ownerSub);

  Optional<MdrRateCard> findByRateCardIdAndVersion(String rateCardId, String version);

  List<MdrRateCard> findByOwnerSubAndMerchantCategoryAndPaymentMethodAndPaymentFlow(
      String ownerSub, String merchantCategory, String paymentMethod, String paymentFlow);
}
