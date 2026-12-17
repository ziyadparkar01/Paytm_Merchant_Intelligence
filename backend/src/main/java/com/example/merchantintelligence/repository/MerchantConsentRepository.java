package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.MerchantConsent;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence interface for DPDP merchant consent records.
 */
public interface MerchantConsentRepository extends JpaRepository<MerchantConsent, Long> {

  Optional<MerchantConsent> findByOwnerSub(String ownerSub);
}
