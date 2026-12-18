package com.example.merchantintelligence.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Represents a merchant payment transaction with payment-mix and settlement metadata.
 */
@Entity
@Table(
    name = "transactions",
    indexes = {
      @Index(name = "idx_transactions_merchant", columnList = "merchant_id"),
      @Index(name = "idx_transactions_time", columnList = "transaction_time"),
      @Index(name = "idx_transactions_status", columnList = "status"),
      @Index(name = "idx_transactions_method", columnList = "payment_method"),
      @Index(name = "idx_transactions_provider", columnList = "payment_provider"),
      @Index(name = "idx_transactions_settlement", columnList = "settlement_status")
    }
)
public class Transaction {

  public static final String DEFAULT_DEMO_MERCHANT_ID = "DEMO_STORE";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "merchant_id", length = 64)
  private String merchantId;

  @Column(name = "reference_id", nullable = false, unique = true, length = 64)
  private String referenceId;

  @Column(name = "customer_label", nullable = false, length = 120)
  private String customerLabel;

  @Column(name = "payment_method", nullable = false, length = 40)
  private String paymentMethod;

  @Column(name = "payment_channel", length = 60)
  private String paymentChannel;

  @Column(nullable = false, precision = 12, scale = 2)
  private BigDecimal amount;

  @Column(name = "fee_amount", precision = 12, scale = 2)
  private BigDecimal feeAmount;

  @Column(name = "settled_amount", precision = 12, scale = 2)
  private BigDecimal settledAmount;

  @Column(nullable = false, length = 30)
  private String status;

  @Column(name = "failure_reason", length = 120)
  private String failureReason;

  @Column(name = "settlement_status", length = 40)
  private String settlementStatus;

  @Column(name = "settlement_batch_id", length = 64)
  private String settlementBatchId;

  @Column(name = "transaction_time", nullable = false)
  private LocalDateTime transactionTime;

  @Column(name = "settled_at")
  private LocalDateTime settledAt;

  @Column(name = "import_batch_id", length = 64)
  private String importBatchId;

  @Column(name = "payment_provider", length = 40)
  private String paymentProvider;

  @Column(name = "provider_source", length = 32)
  private String providerSource;

  @Column(name = "provider_classification_confidence", length = 16)
  private String providerClassificationConfidence;

  @Column(name = "merchant_category", length = 64)
  private String merchantCategory;

  @Column(name = "merchant_location_tier", length = 32)
  private String merchantLocationTier;

  @Column(name = "payment_flow", length = 32)
  private String paymentFlow;

  public Transaction() {
  }

  public Transaction(
      String referenceId,
      String customerLabel,
      String paymentMethod,
      BigDecimal amount,
      String status,
      LocalDateTime transactionTime) {
    this(
        referenceId,
        customerLabel,
        paymentMethod,
        paymentMethod,
        amount,
        BigDecimal.ZERO,
        "SUCCESS".equalsIgnoreCase(status) ? amount : BigDecimal.ZERO,
        status,
        null,
        "SUCCESS".equalsIgnoreCase(status) ? "SETTLED" : "NOT_APPLICABLE",
        null,
        transactionTime,
        "SUCCESS".equalsIgnoreCase(status) ? transactionTime.plusDays(1) : null);
  }

  public Transaction(
      String referenceId,
      String customerLabel,
      String paymentMethod,
      String paymentChannel,
      BigDecimal amount,
      BigDecimal feeAmount,
      BigDecimal settledAmount,
      String status,
      String failureReason,
      String settlementStatus,
      String settlementBatchId,
      LocalDateTime transactionTime,
      LocalDateTime settledAt) {
    this(
        DEFAULT_DEMO_MERCHANT_ID,
        referenceId,
        customerLabel,
        paymentMethod,
        paymentChannel,
        amount,
        feeAmount,
        settledAmount,
        status,
        failureReason,
        settlementStatus,
        settlementBatchId,
        transactionTime,
        settledAt);
  }

  public Transaction(
      String merchantId,
      String referenceId,
      String customerLabel,
      String paymentMethod,
      String paymentChannel,
      BigDecimal amount,
      BigDecimal feeAmount,
      BigDecimal settledAmount,
      String status,
      String failureReason,
      String settlementStatus,
      String settlementBatchId,
      LocalDateTime transactionTime,
      LocalDateTime settledAt) {
    this.merchantId = (merchantId == null || merchantId.isBlank()) ? DEFAULT_DEMO_MERCHANT_ID : merchantId;
    this.referenceId = referenceId;
    this.customerLabel = customerLabel;
    this.paymentMethod = paymentMethod;
    this.paymentChannel = paymentChannel;
    this.amount = amount;
    this.feeAmount = feeAmount;
    this.settledAmount = settledAmount;
    this.status = status;
    this.failureReason = failureReason;
    this.settlementStatus = settlementStatus;
    this.settlementBatchId = settlementBatchId;
    this.transactionTime = transactionTime;
    this.settledAt = settledAt;
  }

  public Long getId() {
    return id;
  }

  public String getMerchantId() {
    return merchantId == null || merchantId.isBlank() ? DEFAULT_DEMO_MERCHANT_ID : merchantId;
  }

  public void setMerchantId(String merchantId) {
    this.merchantId = merchantId;
  }

  public boolean isPanelSample() {
    return referenceId != null && (referenceId.contains("PANEL-SYN-") || referenceId.contains("SIM-POST-"));
  }

  public String getReferenceId() {
    return referenceId;
  }

  public String getCustomerLabel() {
    return customerLabel;
  }

  public String getPaymentMethod() {
    return paymentMethod;
  }

  public String getPaymentChannel() {
    return paymentChannel;
  }

  public BigDecimal getAmount() {
    return amount;
  }

  public BigDecimal getFeeAmount() {
    return feeAmount;
  }

  /** A discrepancy is reconciled separately. Pending amounts are net of recorded fees. */
  public boolean awaitingSettlement() {
    return "SUCCESS".equalsIgnoreCase(status) && "PENDING_SETTLEMENT".equalsIgnoreCase(settlementStatus);
  }

  public BigDecimal pendingNetAmount() {
    if (!awaitingSettlement() || amount == null) return BigDecimal.ZERO;
    return amount.subtract(feeAmount == null ? BigDecimal.ZERO : feeAmount)
        .setScale(2, java.math.RoundingMode.HALF_UP);
  }

  public BigDecimal getSettledAmount() {
    return settledAmount;
  }

  public String getStatus() {
    return status;
  }

  public String getFailureReason() {
    return failureReason;
  }

  public String getSettlementStatus() {
    return settlementStatus;
  }

  public String getSettlementBatchId() {
    return settlementBatchId;
  }

  public LocalDateTime getTransactionTime() {
    return transactionTime;
  }

  public LocalDateTime getSettledAt() {
    return settledAt;
  }

  public String getImportBatchId() {
    return importBatchId;
  }

  public void setImportBatchId(String importBatchId) {
    this.importBatchId = importBatchId;
  }

  public String getPaymentProvider() {
    return paymentProvider == null || paymentProvider.isBlank()
        ? PaymentProvider.UNKNOWN.name()
        : paymentProvider;
  }

  public void setPaymentProvider(String paymentProvider) {
    this.paymentProvider = paymentProvider;
  }

  public String getProviderSource() {
    return providerSource == null || providerSource.isBlank()
        ? ProviderSource.UNCLASSIFIED.name()
        : providerSource;
  }

  public void setProviderSource(String providerSource) {
    this.providerSource = providerSource;
  }

  public String getProviderClassificationConfidence() {
    return providerClassificationConfidence == null || providerClassificationConfidence.isBlank()
        ? "UNCLASSIFIED"
        : providerClassificationConfidence;
  }

  public void setProviderClassificationConfidence(String providerClassificationConfidence) {
    this.providerClassificationConfidence = providerClassificationConfidence;
  }

  public String getMerchantCategory() {
    return merchantCategory;
  }

  public void setMerchantCategory(String merchantCategory) {
    this.merchantCategory = merchantCategory;
  }

  public String getMerchantLocationTier() {
    return merchantLocationTier;
  }

  public void setMerchantLocationTier(String merchantLocationTier) {
    this.merchantLocationTier = merchantLocationTier;
  }

  public String getPaymentFlow() {
    return paymentFlow == null || paymentFlow.isBlank()
        ? PaymentFlow.UNKNOWN.name()
        : paymentFlow;
  }

  public void setPaymentFlow(String paymentFlow) {
    this.paymentFlow = paymentFlow;
  }
}
