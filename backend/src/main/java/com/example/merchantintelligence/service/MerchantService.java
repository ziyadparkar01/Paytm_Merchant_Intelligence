package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.AssistantResponse;
import com.example.merchantintelligence.dto.DailyMetricResponse;
import com.example.merchantintelligence.dto.DashboardResponse;
import com.example.merchantintelligence.dto.InsightsResponse;
import com.example.merchantintelligence.dto.PagedTransactionResponse;
import com.example.merchantintelligence.dto.PeriodMetricResponse;
import com.example.merchantintelligence.dto.TransactionResponse;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.repository.TransactionSpecifications;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

/**
 * Core merchant analytics, transaction filtering, and baseline assistant service.
 */
@Service
public class MerchantService {

  private static final String STATUS_SUCCESS = "SUCCESS";
  private static final String STATUS_FAILED = "FAILED";
  private static final String ASSISTANT_MODE_BASELINE = "RULE_BASED_BASELINE";
  private static final String ASSISTANT_DISCLAIMER =
      "Verified metrics from your active merchant workspace.";
  private static final DateTimeFormatter MONTH_LABEL_FMT = DateTimeFormatter.ofPattern("MMM yyyy");

  private final TransactionRepository repo;

  public MerchantService(TransactionRepository repo) {
    this.repo = repo;
  }

  public List<TransactionResponse> transactions(
      String merchantId,
      String status,
      String paymentMethod,
      String paymentChannel,
      String settlementStatus,
      String search,
      LocalDate fromDate,
      LocalDate toDate) {
    validateDateRange(fromDate, toDate);
    Specification<Transaction> spec = TransactionSpecifications.filterBy(
        normalizeMerchant(merchantId),
        status,
        paymentMethod,
        paymentChannel,
        settlementStatus,
        search,
        fromDate,
        toDate);

    return repo.findAll(spec, Sort.by(Sort.Direction.DESC, "transactionTime")).stream()
        .map(TransactionResponse::from)
        .toList();
  }

  public List<TransactionResponse> transactions(String status) {
    return transactions(Transaction.DEFAULT_DEMO_MERCHANT_ID, status, null, null, null, null, null, null);
  }

  public PagedTransactionResponse searchTransactions(
      String merchantId,
      String status,
      String paymentMethod,
      String paymentChannel,
      String settlementStatus,
      String search,
      LocalDate fromDate,
      LocalDate toDate,
      int page,
      int size) {
    validateDateRange(fromDate, toDate);
    int safePage = Math.max(page, 0);
    int safeSize = Math.min(Math.max(size, 1), 100);

    Specification<Transaction> spec = TransactionSpecifications.filterBy(
        normalizeMerchant(merchantId),
        status,
        paymentMethod,
        paymentChannel,
        settlementStatus,
        search,
        fromDate,
        toDate);
    Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "transactionTime"));
    Page<Transaction> paged = repo.findAll(spec, pageable);

    BigDecimal filteredSuccessAmount = repo.findAll(spec).stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    return new PagedTransactionResponse(
        paged.getContent().stream().map(TransactionResponse::from).toList(),
        paged.getTotalElements(),
        paged.getTotalPages(),
        paged.getNumber(),
        paged.getSize(),
        filteredSuccessAmount
    );
  }

  public DashboardResponse dashboard() {
    return dashboard(Transaction.DEFAULT_DEMO_MERCHANT_ID);
  }

  public DashboardResponse dashboard(String merchantId) {
    String mid = normalizeMerchant(merchantId);
    long totalTransactions = repo.countByMerchantId(mid);
    long successfulTransactions = repo.countByMerchantIdAndStatusIgnoreCase(mid, STATUS_SUCCESS);
    long failedTransactions = repo.countByMerchantIdAndStatusIgnoreCase(mid, STATUS_FAILED);
    BigDecimal totalValue = safeAmount(repo.sumAmountByMerchantAndStatus(mid, STATUS_SUCCESS));

    double successRate = totalTransactions == 0
        ? 0.0
        : Math.round(successfulTransactions * 1000.0 / totalTransactions) / 10.0;

    return new DashboardResponse(
        totalValue,
        totalTransactions,
        successfulTransactions,
        failedTransactions,
        successRate
    );
  }

  public List<DailyMetricResponse> daily() {
    return daily(Transaction.DEFAULT_DEMO_MERCHANT_ID);
  }

  public List<DailyMetricResponse> daily(String merchantId) {
    String mid = normalizeMerchant(merchantId);
    Map<LocalDate, BigDecimal> grouped = repo
        .findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeAsc(mid, STATUS_SUCCESS)
        .stream()
        .collect(Collectors.groupingBy(
            t -> t.getTransactionTime().toLocalDate(),
            TreeMap::new,
            Collectors.reducing(BigDecimal.ZERO, Transaction::getAmount, BigDecimal::add)
        ));

    return grouped.entrySet().stream()
        .map(entry -> new DailyMetricResponse(entry.getKey(), entry.getValue()))
        .toList();
  }

  public List<PeriodMetricResponse> periodAnalytics(String granularity) {
    return periodAnalytics(Transaction.DEFAULT_DEMO_MERCHANT_ID, granularity);
  }

  public List<PeriodMetricResponse> periodAnalytics(String merchantId, String granularity) {
    String mid = normalizeMerchant(merchantId);
    String mode = granularity == null || granularity.isBlank()
        ? "daily"
        : granularity.trim().toLowerCase(Locale.ROOT);

    if (!List.of("daily", "weekly", "monthly").contains(mode)) {
      throw new IllegalArgumentException("Granularity must be one of: daily, weekly, monthly.");
    }

    LocalDate today = LocalDate.now();
    LocalDate rangeStart = switch (mode) {
      case "daily" -> today.minusDays(29);
      case "weekly" -> today.minusWeeks(11).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
      case "monthly" -> today.minusMonths(5).withDayOfMonth(1);
      default -> today.minusDays(29);
    };

    List<Transaction> records = repo.findByMerchantIdAndTransactionTimeBetweenOrderByTransactionTimeAsc(
        mid,
        rangeStart.atStartOfDay(),
        today.plusDays(1).atStartOfDay()
    );

    Map<LocalDate, List<Transaction>> buckets = new TreeMap<>();
    for (Transaction tx : records) {
      LocalDate txDate = tx.getTransactionTime().toLocalDate();
      LocalDate bucketStart = switch (mode) {
        case "daily" -> txDate;
        case "weekly" -> txDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        case "monthly" -> txDate.withDayOfMonth(1);
        default -> txDate;
      };
      buckets.computeIfAbsent(bucketStart, k -> new ArrayList<>()).add(tx);
    }

    return buckets.entrySet().stream()
        .map(entry -> toPeriodMetric(mode, entry.getKey(), entry.getValue()))
        .toList();
  }

  public InsightsResponse insights() {
    return insights(Transaction.DEFAULT_DEMO_MERCHANT_ID);
  }

  public InsightsResponse insights(String merchantId) {
    String mid = normalizeMerchant(merchantId);
    List<Object[]> rows = repo.summarizeSuccessfulByMerchantAndPaymentMethod(mid);
    Map<String, BigDecimal> methodTotals = new LinkedHashMap<>();

    for (Object[] row : rows) {
      String method = String.valueOf(row[0]);
      BigDecimal sum = row[1] instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(row[1]));
      methodTotals.put(method, sum);
    }

    String topMethod = methodTotals.isEmpty()
        ? "No data"
        : methodTotals.keySet().iterator().next();

    String message = methodTotals.isEmpty()
        ? "No successful transactions yet for this merchant."
        : "Highest-value payment method for " + mid + ": " + topMethod + ".";

    return new InsightsResponse(topMethod, methodTotals, message);
  }

  public AssistantResponse answerQuestion(String question) {
    String cleanQuestion = question == null ? "" : question.trim();
    if (cleanQuestion.isBlank() || cleanQuestion.length() > 500) {
      throw new IllegalArgumentException("Question must contain 1–500 characters.");
    }
    return new AssistantResponse(
        answer(cleanQuestion),
        ASSISTANT_MODE_BASELINE,
        ASSISTANT_DISCLAIMER
    );
  }

  public String answer(String question) {
    String q = question.toLowerCase(Locale.ROOT);
    DashboardResponse d = dashboard();

    if (q.contains("fail")) {
      return "There are " + d.failedTransactions() + " failed transactions in this workspace.";
    }
    if (q.contains("success rate")) {
      return "The transaction success rate is " + d.successRate() + "%.";
    }
    if (q.contains("method") || q.contains("channel") || q.contains("upi") || q.contains("card")) {
      return "The highest-value successful payment method is " + insights().topPaymentMethod() + ".";
    }
    if (q.contains("today")) {
      LocalDate today = LocalDate.now();
      LocalDateTime start = today.atStartOfDay();
      LocalDateTime end = today.plusDays(1).atStartOfDay();
      BigDecimal total = safeAmount(
          repo.sumAmountByMerchantStatusAndTimeRange(
              Transaction.DEFAULT_DEMO_MERCHANT_ID, STATUS_SUCCESS, start, end));
      return "Successful payment value recorded today is " + money(total) + ".";
    }
    if (q.contains("total") || q.contains("received") || q.contains("revenue")) {
      return "Total successful transaction value in this workspace is "
          + money(d.totalTransactionValue()) + ".";
    }
    return "Try asking about today's amount, total received, failed transactions, success rate or payment methods.";
  }

  private String normalizeMerchant(String merchantId) {
    return (merchantId == null || merchantId.isBlank())
        ? Transaction.DEFAULT_DEMO_MERCHANT_ID
        : merchantId.trim();
  }

  private PeriodMetricResponse toPeriodMetric(
      String mode,
      LocalDate bucketStart,
      List<Transaction> items) {
    LocalDate bucketEnd = switch (mode) {
      case "daily" -> bucketStart;
      case "weekly" -> bucketStart.plusDays(6);
      case "monthly" -> YearMonth.from(bucketStart).atEndOfMonth();
      default -> bucketStart;
    };

    String label = switch (mode) {
      case "daily" -> bucketStart.toString();
      case "weekly" -> "Wk " + bucketStart.toString();
      case "monthly" -> bucketStart.format(MONTH_LABEL_FMT);
      default -> bucketStart.toString();
    };

    long totalCount = items.size();
    long successCount = items.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .count();
    long failedCount = items.stream()
        .filter(t -> STATUS_FAILED.equalsIgnoreCase(t.getStatus()))
        .count();
    BigDecimal successAmount = items.stream()
        .filter(t -> STATUS_SUCCESS.equalsIgnoreCase(t.getStatus()))
        .map(Transaction::getAmount)
        .reduce(BigDecimal.ZERO, BigDecimal::add);

    double rate = totalCount == 0
        ? 0.0
        : Math.round(successCount * 1000.0 / totalCount) / 10.0;

    return new PeriodMetricResponse(
        label,
        bucketStart,
        bucketEnd,
        successAmount,
        totalCount,
        successCount,
        failedCount,
        rate
    );
  }

  private void validateDateRange(LocalDate fromDate, LocalDate toDate) {
    if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
      throw new IllegalArgumentException("'from' date cannot be after 'to' date.");
    }
  }

  private BigDecimal safeAmount(BigDecimal value) {
    return value == null ? BigDecimal.ZERO : value;
  }

  private String money(BigDecimal amount) {
    return "₹" + amount.setScale(2, RoundingMode.HALF_UP);
  }
}
