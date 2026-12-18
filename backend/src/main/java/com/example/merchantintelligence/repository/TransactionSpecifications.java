package com.example.merchantintelligence.repository;

import com.example.merchantintelligence.model.Transaction;
import jakarta.persistence.criteria.Predicate;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;

/**
 * Composable JPA Criteria {@link Specification} builder for transaction search and filtering.
 */
public final class TransactionSpecifications {

  private TransactionSpecifications() {
  }

  public static Specification<Transaction> filterBy(
      String merchantId,
      String status,
      String paymentMethod,
      String paymentChannel,
      String settlementStatus,
      String search,
      LocalDate fromDate,
      LocalDate toDate) {

    return (root, query, cb) -> {
      List<Predicate> predicates = new ArrayList<>();

      predicates.add(cb.or(cb.isNull(root.get("importBatchId")),
          cb.notLike(root.get("importBatchId"), TransactionRepository.POST_BATCH_PATTERN)));

      if (merchantId != null && !merchantId.isBlank()) {
        predicates.add(cb.equal(root.get("merchantId"), merchantId.trim()));
      }

      addEqualsIgnoreCase(predicates, cb, root.get("status"), status);
      addEqualsIgnoreCase(predicates, cb, root.get("paymentMethod"), paymentMethod);
      addEqualsIgnoreCase(predicates, cb, root.get("paymentChannel"), paymentChannel);
      addEqualsIgnoreCase(predicates, cb, root.get("settlementStatus"), settlementStatus);

      if (search != null && !search.isBlank()) {
        String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
        Predicate refMatch = cb.like(cb.lower(root.get("referenceId")), pattern);
        Predicate customerMatch = cb.like(cb.lower(root.get("customerLabel")), pattern);
        Predicate reasonMatch = cb.like(
            cb.lower(cb.coalesce(root.get("failureReason"), "")),
            pattern);
        predicates.add(cb.or(refMatch, customerMatch, reasonMatch));
      }

      if (fromDate != null) {
        LocalDateTime startOfDay = fromDate.atStartOfDay();
        predicates.add(cb.greaterThanOrEqualTo(root.get("transactionTime"), startOfDay));
      }

      if (toDate != null) {
        LocalDateTime endOfDay = toDate.atTime(LocalTime.MAX);
        predicates.add(cb.lessThanOrEqualTo(root.get("transactionTime"), endOfDay));
      }

      return cb.and(predicates.toArray(Predicate[]::new));
    };
  }

  private static void addEqualsIgnoreCase(
      List<Predicate> predicates,
      jakarta.persistence.criteria.CriteriaBuilder cb,
      jakarta.persistence.criteria.Path<String> path,
      String value) {
    if (value != null && !value.isBlank()) {
      predicates.add(cb.equal(cb.upper(path), value.trim().toUpperCase(Locale.ROOT)));
    }
  }
}
