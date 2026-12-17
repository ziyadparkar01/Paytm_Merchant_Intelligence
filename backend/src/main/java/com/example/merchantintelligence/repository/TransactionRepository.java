package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * JPA repository for querying, filtering, and aggregating merchant transactions in MySQL/TiDB.
 */
public interface TransactionRepository
    extends JpaRepository<Transaction, Long>, JpaSpecificationExecutor<Transaction> {

  @Transactional
  long deleteByMerchantId(String merchantId);

  List<Transaction> findAllByOrderByTransactionTimeDesc();

  List<Transaction> findByMerchantIdOrderByTransactionTimeDesc(String merchantId);

  List<Transaction> findByMerchantIdAndImportBatchIdOrderByTransactionTimeDesc(
      String merchantId, String importBatchId);

  List<Transaction> findByStatusIgnoreCaseOrderByTransactionTimeDesc(String status);

  List<Transaction> findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeDesc(
      String merchantId, String status);

  List<Transaction> findByStatusIgnoreCaseOrderByTransactionTimeAsc(String status);

  List<Transaction> findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeAsc(
      String merchantId, String status);

  List<Transaction> findByTransactionTimeBetweenOrderByTransactionTimeAsc(
      LocalDateTime start, LocalDateTime end);

  List<Transaction> findByMerchantIdAndTransactionTimeBetweenOrderByTransactionTimeAsc(
      String merchantId, LocalDateTime start, LocalDateTime end);

  long countBySettlementStatusIsNull();

  long countByMerchantIdIsNull();

  long countByMerchantId(String merchantId);

  long countByStatusIgnoreCase(String status);

  long countByMerchantIdAndStatusIgnoreCase(String merchantId, String status);

  boolean existsByReferenceId(String referenceId);

  @Query("SELECT t.referenceId FROM Transaction t WHERE t.referenceId IN :refs")
  List<String> findExistingReferenceIds(@Param("refs") Collection<String> refs);

  @Query("SELECT t.referenceId FROM Transaction t WHERE t.referenceId IN :refs AND t.merchantId <> :merchantId")
  List<String> findReferenceIdsOwnedByOtherMerchants(
      @Param("refs") Collection<String> refs,
      @Param("merchantId") String merchantId);

  @Query("SELECT COALESCE(SUM(t.amount), 0) FROM Transaction t WHERE UPPER(t.status) = UPPER(:status)")
  BigDecimal sumAmountByStatus(@Param("status") String status);

  @Query("""
      SELECT COALESCE(SUM(t.amount), 0)
      FROM Transaction t
      WHERE t.merchantId = :merchantId
        AND UPPER(t.status) = UPPER(:status)
      """)
  BigDecimal sumAmountByMerchantAndStatus(
      @Param("merchantId") String merchantId,
      @Param("status") String status);

  @Query("""
      SELECT COALESCE(SUM(t.amount), 0)
      FROM Transaction t
      WHERE UPPER(t.status) = UPPER(:status)
        AND t.transactionTime >= :start
        AND t.transactionTime < :end
      """)
  BigDecimal sumAmountByStatusAndTimeRange(
      @Param("status") String status,
      @Param("start") LocalDateTime start,
      @Param("end") LocalDateTime end);

  @Query("""
      SELECT COALESCE(SUM(t.amount), 0)
      FROM Transaction t
      WHERE t.merchantId = :merchantId
        AND UPPER(t.status) = UPPER(:status)
        AND t.transactionTime >= :start
        AND t.transactionTime < :end
      """)
  BigDecimal sumAmountByMerchantStatusAndTimeRange(
      @Param("merchantId") String merchantId,
      @Param("status") String status,
      @Param("start") LocalDateTime start,
      @Param("end") LocalDateTime end);

  @Query("""
      SELECT COUNT(t)
      FROM Transaction t
      WHERE UPPER(t.status) = UPPER(:status)
        AND t.transactionTime >= :start
        AND t.transactionTime < :end
      """)
  long countByStatusAndTimeRange(
      @Param("status") String status,
      @Param("start") LocalDateTime start,
      @Param("end") LocalDateTime end);

  @Query("""
      SELECT COUNT(t)
      FROM Transaction t
      WHERE t.merchantId = :merchantId
        AND UPPER(t.status) = UPPER(:status)
        AND t.transactionTime >= :start
        AND t.transactionTime < :end
      """)
  long countByMerchantStatusAndTimeRange(
      @Param("merchantId") String merchantId,
      @Param("status") String status,
      @Param("start") LocalDateTime start,
      @Param("end") LocalDateTime end);

  @Query("""
      SELECT t.paymentMethod, COALESCE(SUM(t.amount), 0), COUNT(t)
      FROM Transaction t
      WHERE UPPER(t.status) = 'SUCCESS'
      GROUP BY t.paymentMethod
      ORDER BY COALESCE(SUM(t.amount), 0) DESC
      """)
  List<Object[]> summarizeSuccessfulByPaymentMethod();

  @Query("""
      SELECT t.paymentMethod, COALESCE(SUM(t.amount), 0), COUNT(t)
      FROM Transaction t
      WHERE t.merchantId = :merchantId
        AND UPPER(t.status) = 'SUCCESS'
      GROUP BY t.paymentMethod
      ORDER BY COALESCE(SUM(t.amount), 0) DESC
      """)
  List<Object[]> summarizeSuccessfulByMerchantAndPaymentMethod(@Param("merchantId") String merchantId);
}
