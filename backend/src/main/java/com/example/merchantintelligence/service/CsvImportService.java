package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.SyncResultResponse;
import com.example.merchantintelligence.dto.TransactionResponse;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.ProviderSource;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Parses uploaded merchant or user CSV statements (Paytm, GPay, Razorpay, or bank exports),
 * validates fields, isolates cross-user reference IDs, deduplicates, and persists records
 * under the authenticated user's active workspace.
 */
@Service
public class CsvImportService {

  private static final int MAX_CSV_ROWS = 2000;
  private static final int MAX_ROW_ERRORS = 25;
  private static final long MAX_FILE_BYTES = 10L * 1024L * 1024L;

  public record CsvParseOutcome(
      List<Transaction> transactions,
      int rejectedCount,
      List<String> rowErrors,
      String normalizedSource
  ) {
  }

  private static final List<DateTimeFormatter> DATE_TIME_FORMATTERS = List.of(
      DateTimeFormatter.ISO_LOCAL_DATE_TIME,
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
      DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss"),
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss"),
      DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm"),
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
  );

  private static final List<DateTimeFormatter> DATE_FORMATTERS = List.of(
      DateTimeFormatter.ISO_LOCAL_DATE,
      DateTimeFormatter.ofPattern("dd-MM-yyyy"),
      DateTimeFormatter.ofPattern("dd/MM/yyyy"),
      DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH),
      DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
  );

  private final MerchantUserRepository userRepo;
  private final GatewayService gatewayService;
  private final LivePaymentStreamService streamService;
  private final TransactionRepository txRepo;
  private final PdfStatementParser pdfParser;

  public CsvImportService(
      MerchantUserRepository userRepo,
      GatewayService gatewayService,
      LivePaymentStreamService streamService) {
    this(userRepo, gatewayService, streamService, null, new PdfStatementParser());
  }

  @Autowired
  public CsvImportService(
      MerchantUserRepository userRepo,
      GatewayService gatewayService,
      LivePaymentStreamService streamService,
      TransactionRepository txRepo,
      PdfStatementParser pdfParser) {
    this.userRepo = userRepo;
    this.gatewayService = gatewayService;
    this.streamService = streamService;
    this.txRepo = txRepo;
    this.pdfParser = pdfParser != null ? pdfParser : new PdfStatementParser();
  }

  public SyncResultResponse importCsv(String ownerSub, MultipartFile file) {
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("Please select a non-empty PDF or CSV statement file.");
    }
    if (file.getSize() > MAX_FILE_BYTES) {
      throw new IllegalArgumentException("Statement file exceeds the 10 MB upload limit.");
    }
    String filename = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
    String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
    boolean isPdf = filename.endsWith(".pdf") || contentType.contains("pdf");
    boolean isCsv = filename.endsWith(".csv") || filename.endsWith(".txt")
        || contentType.contains("csv") || contentType.contains("text/plain");
    if (!filename.isBlank() && !isPdf && !isCsv) {
      throw new IllegalArgumentException("Unsupported file format. Upload a valid .csv or .pdf statement.");
    }

    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String merchantId = user.getActiveMerchantId();

    Set<String> warnings = new LinkedHashSet<>();
    List<Transaction> parsed;
    int rejectedCount = 0;
    List<String> rowErrors = List.of();
    String normalizedSource = isPdf ? "PDF_STATEMENT" : "MERCHANT_CSV";

    try (InputStream is = file.getInputStream()) {
      if (isPdf) {
        parsed = pdfParser.parse(merchantId, is);
        warnings.add("PDF entries show transfer direction only. Payment outcomes, fees and settlements are unknown.");
      } else {
        CsvParseOutcome outcome = parseCsvDetailed(merchantId, is, warnings);
        parsed = outcome.transactions();
        rejectedCount = outcome.rejectedCount();
        rowErrors = outcome.rowErrors();
        normalizedSource = outcome.normalizedSource();
      }
    } catch (IOException ex) {
      throw new IllegalArgumentException("Could not read uploaded statement file.", ex);
    }

    if (parsed.isEmpty()) {
      String detail = rowErrors.isEmpty()
          ? "Uploaded statement contains no valid transaction rows."
          : "All rows failed validation: " + String.join(" | ", rowErrors.stream().limit(3).toList());
      throw new IllegalArgumentException(detail);
    }

    List<Transaction> isolated = isolateCrossUserReferenceIds(merchantId, parsed);
    int inserted = gatewayService.saveDeduplicated(isolated);
    isolated.stream().limit(5).forEach(tx ->
        streamService.publishPayment(merchantId, TransactionResponse.from(tx)));

    String sourceType = isPdf ? "PDF" : "CSV";
    String msg = rejectedCount > 0
        ? String.format(
            "Imported %d valid transactions from %s (%d new, %d duplicates, %d invalid rows skipped).",
            isolated.size(), sourceType, inserted, isolated.size() - inserted, rejectedCount)
        : String.format(
            "Imported %d transactions from %s (%d new, %d already in your workspace).",
            isolated.size(), sourceType, inserted, isolated.size() - inserted);

    if (!warnings.isEmpty()) {
      msg += " Limited data. " + String.join(" ", warnings);
    }

    return new SyncResultResponse(
        merchantId,
        isPdf ? "PDF_IMPORT" : "CSV_IMPORT",
        isolated.size(),
        inserted,
        isolated.size() - inserted,
        LocalDateTime.now(),
        msg,
        rejectedCount,
        rowErrors,
        normalizedSource
    );
  }

  List<Transaction> parseStream(String merchantId, InputStream inputStream) throws IOException {
    CsvParseOutcome outcome = parseCsvDetailed(merchantId, inputStream);
    if (!outcome.rowErrors().isEmpty() && outcome.transactions().isEmpty()) {
      throw new IllegalArgumentException(outcome.rowErrors().get(0));
    }
    if (!outcome.rowErrors().isEmpty()) {
      throw new IllegalArgumentException(outcome.rowErrors().get(0));
    }
    return outcome.transactions();
  }

  public CsvParseOutcome parseCsvDetailed(String merchantId, InputStream inputStream) throws IOException {
    return parseCsvDetailed(merchantId, inputStream, new LinkedHashSet<>());
  }

  private CsvParseOutcome parseCsvDetailed(String merchantId, InputStream inputStream, Set<String> warnings)
      throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
    String headerLine = reader.readLine();
    if (headerLine == null || headerLine.isBlank()) {
      throw new IllegalArgumentException("CSV header row is missing.");
    }

    String[] headers = splitCsvLine(headerLine.replace("\uFEFF", ""));
    Map<String, Integer> colIndex = new HashMap<>();
    for (int i = 0; i < headers.length; i++) {
      colIndex.put(normalizeHeader(headers[i]), i);
    }

    Integer refCol = findColumn(colIndex, "reference_id", "transaction_id", "txn_id", "order_id", "payment_id", "utr", "utr_no", "rrn", "id");
    Integer amountCol = findColumn(colIndex, "amount", "amount_inr", "transaction_amount", "txn_amount", "paid_amount", "value");
    Integer creditCol = findColumn(colIndex, "credit", "credit_amount", "deposit");
    Integer debitCol = findColumn(colIndex, "debit", "debit_amount", "withdrawal");
    Integer statusCol = findColumn(colIndex, "status", "transaction_status", "txn_status", "state");
    Integer timeCol = findColumn(colIndex, "transaction_time", "date", "txn_date", "created_at", "timestamp", "time");

    if (amountCol == null && creditCol == null && debitCol == null) {
      throw new IllegalArgumentException(
          "CSV missing required amount column (e.g. amount, amount_inr, credit, or debit).");
    }

    Integer customerCol = findColumn(colIndex,
        "customer_label", "customer", "customer_name", "name", "paid_to",
        "counterparty", "merchant", "vpa", "upi_id", "email", "particulars", "description", "narration", "remarks");
    Integer methodCol = findColumn(colIndex, "payment_method", "method", "mode", "type");
    Integer channelCol = findColumn(colIndex, "payment_channel", "channel", "app", "wallet", "source");
    Integer failureCol = findColumn(colIndex, "failure_reason", "error_reason", "reason", "remark");
    Integer feeCol = findColumn(colIndex, "fee_amount", "fee", "mdr", "charges");
    Integer settlementStatusCol = findColumn(colIndex, "settlement_status");
    Integer batchCol = findColumn(colIndex, "settlement_batch_id", "batch_id");
    Integer settledCol = findColumn(colIndex, "settled_amount", "net_amount");
    Integer settledAtCol = findColumn(colIndex, "settled_at", "settlement_time", "settlement_date");
    Integer providerCol = findColumn(colIndex, "payment_provider", "provider", "upi_provider", "psp");
    Integer providerSourceCol = findColumn(colIndex, "provider_source", "attribution_source");
    Integer merchantCategoryCol = findColumn(colIndex, "merchant_category", "mcc_category");
    Integer locationTierCol = findColumn(colIndex, "merchant_location_tier", "location_tier", "city_tier");
    Integer flowCol = findColumn(colIndex, "payment_flow", "flow", "checkout_flow", "acceptance_flow");

    List<Transaction> rows = new ArrayList<>();
    List<String> rowErrors = new ArrayList<>();
    int rejectedCount = 0;
    String line;
    int lineNum = 1;
    while ((line = reader.readLine()) != null) {
      lineNum++;
      if (line.isBlank()) {
        continue;
      }
      if (rows.size() + rejectedCount >= MAX_CSV_ROWS) {
        throw new IllegalArgumentException("CSV upload supports at most " + MAX_CSV_ROWS + " rows per file.");
      }

      try {
        String[] cells = splitCsvLine(line);
        String rawAmount = readCell(cells, amountCol, "");
        if (rawAmount.isBlank()) rawAmount = readCell(cells, creditCol, "");
        boolean debit = rawAmount.isBlank();
        if (debit) rawAmount = readCell(cells, debitCol, "");
        BigDecimal amount = parseAmount(rawAmount, lineNum);
        String customer = truncate(readCell(cells, customerCol, "CSV Transaction"), 120);
        String rawTime = readCell(cells, timeCol, "");
        LocalDateTime txTime = parseTime(rawTime, lineNum);

        String rawStatus = readCell(cells, statusCol, "");
        String status = resolveStatus(rawStatus, lineNum);

        String rawMethod = readCell(cells, methodCol, "");
        String rawChannel = readCell(cells, channelCol, "");
        String method = resolveMethod(rawMethod, rawChannel, customer);
        String channel = resolveChannel(rawChannel, method, customer);
        if ((debit || "DEBITED".equalsIgnoreCase(rawStatus))
            && !channel.endsWith("_DEBIT") && !channel.endsWith("_SENT") && !channel.endsWith("_PAID")) {
          channel = truncate(channel, 54) + "_DEBIT";
        }

        String rawRef = readCell(cells, refCol, "");
        String refId = truncate(
            rawRef.isBlank() ? syntheticRowHash(rawTime, customer, amount, lineNum) : rawRef,
            64);

        String failureReason = readCell(cells, failureCol, null);
        if ("FAILED".equals(status) && failureReason == null) {
          // Keep the source description without assigning fault to a customer or gateway.
          String detail = rawStatus.toUpperCase(Locale.ROOT);
          if (!"FAILED".equals(detail) && !"FAILURE".equals(detail)) {
            failureReason = detail;
          }
        }

        BigDecimal fee = parseOptionalAmount(readCell(cells, feeCol, ""));
        BigDecimal settled = parseOptionalAmount(readCell(cells, settledCol, ""));
        String settlementStatus = readCell(cells, settlementStatusCol, "UNKNOWN").toUpperCase(Locale.ROOT);
        String batchId = truncate(readCell(cells, batchCol, null), 64);
        String rawSettledAt = readCell(cells, settledAtCol, "");
        LocalDateTime settledAt = parseSettlementTime(rawSettledAt, rawTime, txTime, settlementStatus, lineNum);

        if ("FAILED".equals(status) || "PENDING".equals(status)) {
          settlementStatus = "NOT_APPLICABLE";
          settled = null;
          settledAt = null;
          batchId = null;
        } else if ("UNKNOWN".equals(status)) {
          warnings.add("Missing payment statuses remain unknown.");
        } else if ("UNKNOWN".equals(settlementStatus) || fee == null
            || (("SETTLED".equals(settlementStatus) || "DISCREPANCY".equals(settlementStatus))
                && (settledAt == null || settled == null))) {
          warnings.add("Some fees or settlement details are unavailable. Reconciliation may be incomplete.");
        }
        if (rawTime.isBlank()) {
          warnings.add("Missing transaction dates use the upload time.");
        } else if (!rawTime.contains(":")) {
          warnings.add("Date-only transactions use noon. Hourly trends may be unreliable.");
        }
        if (!rawSettledAt.isBlank() && settledAt == null) {
          warnings.add("Some settlement times could not be used to measure delays.");
        }
        if ("UNKNOWN".equals(method)) {
          warnings.add("Some payment methods are unknown.");
        }

        Transaction tx = new Transaction(
            merchantId,
            refId,
            customer,
            method,
            channel,
            amount.setScale(2, RoundingMode.HALF_UP),
            fee,
            settled,
            status,
            truncate(failureReason, 120),
            truncate(settlementStatus, 40),
            batchId,
            txTime,
            settledAt
        );
        // Provider attribution: ONLY explicit provider column; never infer from UPI or description.
        String rawProvider = readCell(cells, providerCol, "");
        PaymentProvider provider = PaymentProvider.parseExplicit(rawProvider);
        ProviderSource provSource = ProviderSource.parseOrDefault(
            readCell(cells, providerSourceCol, ""), provider);
        tx.setPaymentProvider(provider.name());
        tx.setProviderSource(provSource.name());
        tx.setProviderClassificationConfidence(
            provider == PaymentProvider.UNKNOWN
                ? "UNCLASSIFIED"
                : (provSource == ProviderSource.MANUAL_DECLARED ? "MEDIUM" : "HIGH"));
        String cat = readCell(cells, merchantCategoryCol, "");
        if (!cat.isBlank()) tx.setMerchantCategory(truncate(cat, 64));
        String tier = readCell(cells, locationTierCol, "");
        if (!tier.isBlank()) tx.setMerchantLocationTier(truncate(tier, 32));
        // Payment flow: ONLY explicit flow column; never infer from method or provider alone.
        PaymentFlow flow = PaymentFlow.parseExplicit(readCell(cells, flowCol, ""));
        tx.setPaymentFlow(flow.name());
        rows.add(tx);
      } catch (IllegalArgumentException rowEx) {
        rejectedCount++;
        if (rowErrors.size() < MAX_ROW_ERRORS) {
          rowErrors.add("Row " + lineNum + ": " + rowEx.getMessage());
        }
      }
    }

    String source = inferNormalizedSource(rows);
    return new CsvParseOutcome(rows, rejectedCount, rowErrors, source);
  }

  private String inferNormalizedSource(List<Transaction> rows) {
    long paytmCount = rows.stream().filter(t -> t.getPaymentChannel().contains("PAYTM")).count();
    long gpayCount = rows.stream().filter(t -> t.getPaymentChannel().contains("GPAY")).count();
    if (paytmCount > 0 && paytmCount >= gpayCount) {
      return "PAYTM_MERCHANT_CSV";
    }
    if (gpayCount > 0) {
      return "GPAY_OR_UPI_CSV";
    }
    return "GENERIC_MERCHANT_CSV";
  }

  public List<Transaction> isolateCrossUserReferenceIds(String merchantId, List<Transaction> parsed) {
    if (txRepo == null || parsed.isEmpty()) {
      return parsed;
    }
    List<String> refs = parsed.stream().map(Transaction::getReferenceId).toList();
    Set<String> takenElsewhere = new HashSet<>(txRepo.findReferenceIdsOwnedByOtherMerchants(refs, merchantId));
    if (takenElsewhere.isEmpty()) {
      return parsed;
    }
    String tag = shortScopeTag(merchantId) + "-";
    List<Transaction> updated = new ArrayList<>(parsed.size());
    for (Transaction tx : parsed) {
      if (takenElsewhere.contains(tx.getReferenceId())) {
        String scopedRef = truncate(tag + tx.getReferenceId(), 64);
        Transaction scoped = new Transaction(
            tx.getMerchantId(),
            scopedRef,
            tx.getCustomerLabel(),
            tx.getPaymentMethod(),
            tx.getPaymentChannel(),
            tx.getAmount(),
            tx.getFeeAmount(),
            tx.getSettledAmount(),
            tx.getStatus(),
            tx.getFailureReason(),
            tx.getSettlementStatus(),
            tx.getSettlementBatchId(),
            tx.getTransactionTime(),
            tx.getSettledAt()
        );
        scoped.setPaymentProvider(tx.getPaymentProvider());
        scoped.setProviderSource(tx.getProviderSource());
        scoped.setProviderClassificationConfidence(tx.getProviderClassificationConfidence());
        scoped.setPaymentFlow(tx.getPaymentFlow());
        scoped.setMerchantCategory(tx.getMerchantCategory());
        scoped.setMerchantLocationTier(tx.getMerchantLocationTier());
        updated.add(scoped);
      } else {
        updated.add(tx);
      }
    }
    return updated;
  }

  private Integer findColumn(Map<String, Integer> colIndex, String... aliases) {
    for (String alias : aliases) {
      Integer idx = colIndex.get(alias);
      if (idx != null) {
        return idx;
      }
    }
    return null;
  }

  private String normalizeHeader(String raw) {
    return unquote(raw)
        .toLowerCase(Locale.ROOT)
        .replaceAll("[\\s\\-/()]+", "_")
        .replaceAll("^_+|_+$", "");
  }

  private String readCell(String[] cells, Integer idx, String fallback) {
    if (idx == null || idx >= cells.length) {
      return fallback;
    }
    String val = unquote(cells[idx]).trim();
    return val.isBlank() ? fallback : val;
  }

  private LocalDateTime parseSettlementTime(String raw, String rawTime, LocalDateTime txTime,
      String settlementStatus, int lineNum) {
    // Neither noon on a date-only row nor the upload time is a measured endpoint.
    if (!raw.contains(":") || !rawTime.contains(":") || "PENDING_SETTLEMENT".equals(settlementStatus)
        || "UNMATCHED".equals(settlementStatus) || "NOT_APPLICABLE".equals(settlementStatus)) {
      return null;
    }
    try {
      LocalDateTime reported = parseTime(raw, lineNum);
      return reported.isBefore(txTime) ? null : reported;
    } catch (IllegalArgumentException ignored) {
      return null; // Preserve the payment and warn about the unusable optional timestamp.
    }
  }

  private BigDecimal parseAmount(String raw, int lineNum) {
    if (raw.isBlank()) {
      throw new IllegalArgumentException("Missing amount on CSV row " + lineNum);
    }
    String cleaned = cleanAmountString(raw);
    try {
      BigDecimal val = new BigDecimal(cleaned).abs();
      if (val.compareTo(BigDecimal.ZERO) <= 0) {
        throw new IllegalArgumentException("Amount must be positive on CSV row " + lineNum);
      }
      return val;
    } catch (NumberFormatException ex) {
      throw new IllegalArgumentException("Invalid numeric amount '" + raw + "' on CSV row " + lineNum);
    }
  }

  private BigDecimal parseOptionalAmount(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return new BigDecimal(cleanAmountString(raw)).setScale(2, RoundingMode.HALF_UP);
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private String cleanAmountString(String raw) {
    return raw
        .replace("₹", "")
        .replaceAll("(?i)\\b(?:rs\\.?|inr)", "")
        .replace(",", "")
        .replace("+", "")
        .trim();
  }

  private String resolveStatus(String rawStatus, int lineNum) {
    if (rawStatus.isBlank() || "UNKNOWN".equalsIgnoreCase(rawStatus)) {
      return "UNKNOWN";
    }
    String upper = rawStatus.trim().toUpperCase(Locale.ROOT);
    return switch (upper) {
      case "SUCCESS", "CAPTURED", "COMPLETED", "PAID", "SETTLED", "CREDITED", "CREDIT", "DEBITED", "DONE", "TRUE" -> "SUCCESS";
      case "FAILED", "FAILURE", "DECLINED", "ERROR", "REVERSED", "CANCELLED", "TIMEOUT" -> "FAILED";
      case "PENDING", "AUTHORIZED", "CREATED", "INITIATED", "PROCESSING" -> "PENDING";
      default -> throw new IllegalArgumentException("Invalid status '" + rawStatus + "' on CSV row " + lineNum);
    };
  }

  private String resolveMethod(String rawMethod, String rawChannel, String customer) {
    String combined = (rawMethod + " " + rawChannel + " " + customer).toUpperCase(Locale.ROOT);
    if (combined.contains("CARD") || combined.contains("VISA") || combined.contains("MASTERCARD") || combined.contains("RUPAY")) {
      return "CARD";
    }
    if (combined.contains("NETBANK") || combined.contains("NEFT") || combined.contains("IMPS") || combined.contains("RTGS")) {
      return "NETBANKING";
    }
    if (combined.contains("WALLET")) {
      return "WALLET";
    }
    return combined.contains("UPI") || combined.contains("GPAY") || combined.contains("PHONEPE")
        || combined.matches(".*@(OKAXIS|OKICICI|OKHDFC|OKSBI|PAYTM|PTSBI|PTYES|YBL|IBL|AXL)\\b.*")
        ? "UPI" : "UNKNOWN";
  }

  private String resolveChannel(String rawChannel, String method, String customer) {
    if (rawChannel != null && !rawChannel.isBlank()) {
      return truncate(rawChannel.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "_"), 60);
    }
    String hint = customer == null ? "" : customer.toLowerCase(Locale.ROOT);
    if ("UPI".equals(method)) {
      if (hint.contains("okaxis") || hint.contains("okicici") || hint.contains("okhdfc") || hint.contains("oksbi") || hint.contains("gpay")) {
        return "GPAY_UPI";
      }
      if (hint.contains("paytm") || hint.contains("ptsbi") || hint.contains("ptyes")) {
        return "PAYTM_UPI";
      }
      if (hint.contains("@ybl") || hint.contains("@ibl") || hint.contains("@axl") || hint.contains("phonepe")) {
        return "PHONEPE_UPI";
      }
    }
    return method;
  }

  private LocalDateTime parseTime(String raw, int lineNum) {
    if (raw == null || raw.isBlank()) {
      return LocalDateTime.now();
    }
    String value = raw.trim();
    for (DateTimeFormatter fmt : DATE_TIME_FORMATTERS) {
      try {
        return LocalDateTime.parse(value, fmt);
      } catch (Exception ignored) {
        // Try next pattern
      }
    }
    for (DateTimeFormatter fmt : DATE_FORMATTERS) {
      try {
        return LocalDate.parse(value, fmt).atTime(12, 0);
      } catch (Exception ignored) {
        // Try next pattern
      }
    }
    throw new IllegalArgumentException(
        "Invalid transaction_time '" + raw + "' on CSV row " + lineNum + " (use YYYY-MM-DD, DD/MM/YYYY, or YYYY-MM-DDTHH:MM:SS)");
  }

  private String syntheticRowHash(String rawTime, String customer, BigDecimal amount, int lineNum) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest((rawTime + "|" + customer + "|" + amount + "|" + lineNum).getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder("CSV-");
      for (int i = 0; i < 6; i++) {
        sb.append(String.format("%02X", digest[i]));
      }
      return sb.toString();
    } catch (Exception ex) {
      return "CSV-ROW-" + lineNum;
    }
  }

  private String shortScopeTag(String merchantId) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(merchantId.getBytes(StandardCharsets.UTF_8));
      return String.format("%02x%02x%02x", digest[0], digest[1], digest[2]);
    } catch (Exception ex) {
      return "u";
    }
  }

  private String unquote(String value) {
    if (value == null) {
      return "";
    }
    String trimmed = value.trim();
    if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
      return trimmed.substring(1, trimmed.length() - 1).replace("\"\"", "\"");
    }
    return trimmed;
  }

  private String truncate(String val, int maxLen) {
    if (val == null || val.length() <= maxLen) {
      return val;
    }
    return val.substring(0, maxLen);
  }

  private String[] splitCsvLine(String line) {
    return line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
  }
}
