package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * Tracks explicit, revocable DPDP consent per merchant user before transaction upload and AI processing.
 */
@Entity
@Table(name = "merchant_consents")
public class MerchantConsent {

  public static final String CURRENT_VERSION = "DPDP-2026.1";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "owner_sub", nullable = false, unique = true, length = 128)
  private String ownerSub;

  @Column(name = "consent_version", nullable = false, length = 32)
  private String consentVersion;

  @Column(name = "transaction_analysis_allowed", nullable = false)
  private boolean transactionAnalysisAllowed;

  @Column(name = "anonymized_ai_processing_allowed", nullable = false)
  private boolean anonymizedAiProcessingAllowed;

  @Column(name = "action_recommendations_allowed", nullable = false)
  private boolean actionRecommendationsAllowed;

  @Column(name = "granted_at")
  private LocalDateTime grantedAt;

  @Column(name = "revoked_at")
  private LocalDateTime revokedAt;

  public MerchantConsent() {
  }

  public MerchantConsent(
      String ownerSub,
      String consentVersion,
      boolean transactionAnalysisAllowed,
      boolean anonymizedAiProcessingAllowed,
      boolean actionRecommendationsAllowed,
      LocalDateTime grantedAt) {
    this.ownerSub = ownerSub;
    this.consentVersion = consentVersion;
    this.transactionAnalysisAllowed = transactionAnalysisAllowed;
    this.anonymizedAiProcessingAllowed = anonymizedAiProcessingAllowed;
    this.actionRecommendationsAllowed = actionRecommendationsAllowed;
    this.grantedAt = grantedAt;
  }

  public boolean isActive() {
    return grantedAt != null
        && revokedAt == null
        && transactionAnalysisAllowed
        && anonymizedAiProcessingAllowed
        && actionRecommendationsAllowed;
  }

  public void grant(
      String version,
      boolean analysisAllowed,
      boolean aiAllowed,
      boolean actionAllowed,
      LocalDateTime timestamp) {
    this.consentVersion = version;
    this.transactionAnalysisAllowed = analysisAllowed;
    this.anonymizedAiProcessingAllowed = aiAllowed;
    this.actionRecommendationsAllowed = actionAllowed;
    this.grantedAt = timestamp;
    this.revokedAt = null;
  }

  public void revoke(LocalDateTime timestamp) {
    this.transactionAnalysisAllowed = false;
    this.anonymizedAiProcessingAllowed = false;
    this.actionRecommendationsAllowed = false;
    this.revokedAt = timestamp;
  }

  public Long getId() {
    return id;
  }

  public String getOwnerSub() {
    return ownerSub;
  }

  public String getConsentVersion() {
    return consentVersion;
  }

  public boolean isTransactionAnalysisAllowed() {
    return transactionAnalysisAllowed;
  }

  public boolean isAnonymizedAiProcessingAllowed() {
    return anonymizedAiProcessingAllowed;
  }

  public boolean isActionRecommendationsAllowed() {
    return actionRecommendationsAllowed;
  }

  public LocalDateTime getGrantedAt() {
    return grantedAt;
  }

  public LocalDateTime getRevokedAt() {
    return revokedAt;
  }
}
