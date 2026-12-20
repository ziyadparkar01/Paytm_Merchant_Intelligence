package com.example.merchantintelligence.service;

import com.example.merchantintelligence.model.Transaction;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/**
 * Extracts payment transactions from Google Pay, Paytm, PhonePe, and bank statement PDFs
 * using Apache PDFBox text extraction.
 */
@Component
public class PdfStatementParser {

  private static final int MAX_PDF_ROWS = 2000;

  // Matches lines such as: "28 Aug, 2026 Received from Shazia Parkar ₹20"
  private static final Pattern GPAY_HEADER_LINE = Pattern.compile(
      "^(\\d{1,2}\\s+[A-Za-z]{3},?\\s+\\d{4})\\s+"
          + "(Paid to|Received from|Sent to|Money sent to|Money received from)\\s+"
          + "(.+?)\\s+(?:₹|Rs\\.?\\s*)([0-9,]+(?:\\.\\d{1,2})?)$",
      Pattern.CASE_INSENSITIVE
  );

  // Fallback generic line starting with a date and ending with an amount (with optional CR/DR)
  private static final Pattern GENERIC_DATE_AMOUNT_LINE = Pattern.compile(
      "^(\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4}|\\d{4}-\\d{2}-\\d{2}|\\d{1,2}\\s+[A-Za-z]{3},?\\s+\\d{4})\\s+"
          + "(.+?)\\s+(?:[+-]?\\s*(?:₹|Rs\\.?|INR)?\\s*)([0-9,]+(?:\\.\\d{1,2})?)\\s*(CR|DR|Cr|Dr)?$"
  );

  private static final Pattern TIME_PATTERN = Pattern.compile("\\b(\\d{1,2}:\\d{2}(?::\\d{2})?\\s*(?:AM|PM)?)\\b", Pattern.CASE_INSENSITIVE);
  private static final Pattern TXN_ID_PATTERN = Pattern.compile(
      "(?:UPI\\s+Transaction\\s+ID|Transaction\\s+ID|Txn\\s*ID|Order\\s*ID|UTR|Ref(?:erence)?\\s*(?:No|ID)?)"
          + "\\s*[:#-]?\\s*([A-Za-z0-9_-]{6,64})",
      Pattern.CASE_INSENSITIVE
  );

  private static final List<DateTimeFormatter> DATE_FORMATTERS = List.of(
      DateTimeFormatter.ofPattern("d MMM, yyyy", Locale.ENGLISH),
      DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH),
      DateTimeFormatter.ofPattern("dd/MM/yyyy"),
      DateTimeFormatter.ofPattern("dd-MM-yyyy"),
      DateTimeFormatter.ofPattern("d/M/yyyy"),
      DateTimeFormatter.ofPattern("d-M-yyyy"),
      DateTimeFormatter.ISO_LOCAL_DATE
  );

  private static final List<DateTimeFormatter> TIME_FORMATTERS = List.of(
      DateTimeFormatter.ofPattern("hh:mm a", Locale.ENGLISH),
      DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH),
      DateTimeFormatter.ofPattern("HH:mm:ss"),
      DateTimeFormatter.ofPattern("HH:mm")
  );

  public List<Transaction> parse(String merchantId, InputStream inputStream) throws IOException {
    byte[] pdfBytes = inputStream.readAllBytes();
    if (pdfBytes.length == 0) {
      throw new IllegalArgumentException("Uploaded PDF file is empty.");
    }

    String extractedText;
    try (PDDocument document = Loader.loadPDF(pdfBytes)) {
      if (document.isEncrypted()) {
        throw new IllegalArgumentException(
            "This PDF is password-protected. Please unlock/print-to-PDF without a password and upload again.");
      }
      PDFTextStripper stripper = new PDFTextStripper();
      stripper.setSortByPosition(true);
      extractedText = stripper.getText(document);
    } catch (IllegalArgumentException ex) {
      throw ex;
    } catch (Exception ex) {
      throw new IllegalArgumentException("Could not read PDF statement: " + ex.getMessage(), ex);
    }

    return parseExtractedText(merchantId, extractedText);
  }

  List<Transaction> parseExtractedText(String merchantId, String text) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException("No readable text found inside the PDF statement.");
    }

    String sourcePrefix = detectSourcePrefix(text);
    String[] lines = text.split("\\r?\\n");
    List<Transaction> transactions = new ArrayList<>();

    for (int i = 0; i < lines.length; i++) {
      String line = lines[i].trim();
      if (line.isBlank() || isSummaryHeaderLine(line)) {
        continue;
      }

      ParsedEntry entry = matchEntry(line, sourcePrefix);
      if (entry == null) {
        continue;
      }

      if (transactions.size() >= MAX_PDF_ROWS) {
        break;
      }

      // Inspect up to 2 following lines for time ("12:20 PM") and "UPI Transaction ID: ..."
      LocalTime txTime = LocalTime.NOON;
      String refId = "";
      String extraContext = "";
      for (int lookahead = 1; lookahead <= 2 && i + lookahead < lines.length; lookahead++) {
        String next = lines[i + lookahead].trim();
        if (next.isBlank() || matchEntry(next, sourcePrefix) != null) {
          break;
        }
        extraContext += " " + next;
        Matcher idMatcher = TXN_ID_PATTERN.matcher(next);
        if (idMatcher.find() && refId.isBlank()) {
          refId = idMatcher.group(1).trim();
        }
        Matcher timeMatcher = TIME_PATTERN.matcher(next);
        if (timeMatcher.find()) {
          txTime = parseTimeOrDefault(timeMatcher.group(1).trim(), txTime);
        }
      }

      if (refId.isBlank()) {
        Matcher inlineId = TXN_ID_PATTERN.matcher(line);
        if (inlineId.find()) {
          refId = inlineId.group(1).trim();
        }
      }
      if (refId.isBlank()) {
        refId = syntheticId(entry.date(), entry.counterparty(), entry.amount(), i);
      }

      LocalDateTime timestamp = LocalDateTime.of(entry.date(), txTime);
      String method = detectMethod(entry.description() + extraContext, sourcePrefix);
      BigDecimal amount = entry.amount().setScale(2, RoundingMode.HALF_UP);

      // Statement direction describes cash flow, not a gateway outcome or payout.
      transactions.add(new Transaction(
          merchantId,
          truncate(refId, 64),
          truncate(entry.counterparty(), 120),
          method,
          truncate(entry.channel(), 60),
          amount,
          null,
          null,
          "UNKNOWN",
          null,
          "UNKNOWN",
          null,
          timestamp,
          null
      ));
    }

    if (transactions.isEmpty()) {
      throw new IllegalArgumentException(
          "No transactions recognized in this PDF. Upload a Google Pay, Paytm, or Bank statement PDF.");
    }

    return transactions;
  }

  private record ParsedEntry(
      LocalDate date,
      String counterparty,
      String channel,
      String description,
      BigDecimal amount) {
  }

  private ParsedEntry matchEntry(String line, String sourcePrefix) {
    Matcher gpay = GPAY_HEADER_LINE.matcher(line);
    if (gpay.matches()) {
      LocalDate date = parseDate(gpay.group(1));
      if (date == null) {
        return null;
      }
      String verb = gpay.group(2).toLowerCase(Locale.ROOT);
      String counterparty = gpay.group(3).trim();
      BigDecimal amount = parseRupees(gpay.group(4));
      if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
        return null;
      }
      boolean received = verb.contains("received");
      String channel = sourcePrefix + (received ? "_RECEIVED" : "_SENT");
      return new ParsedEntry(date, counterparty, channel, line, amount);
    }

    Matcher generic = GENERIC_DATE_AMOUNT_LINE.matcher(line);
    if (generic.matches()) {
      LocalDate date = parseDate(generic.group(1));
      if (date == null) {
        return null;
      }
      String desc = generic.group(2).trim();
      BigDecimal amount = parseRupees(generic.group(3));
      String crDr = generic.group(4);
      if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0 || isNonTransactionDesc(desc)) {
        return null;
      }
      String lowerDesc = desc.toLowerCase(Locale.ROOT);
      boolean received = crDr != null ? "cr".equalsIgnoreCase(crDr)
          : lowerDesc.contains("received") || lowerDesc.contains("credit") || lowerDesc.contains("refund");
      String counterparty = desc
          .replaceAll("(?i)^(Paid to|Received from|Sent to|Money sent to|Money received from)\\s+", "")
          .trim();
      if (counterparty.isBlank()) {
        counterparty = desc;
      }
      String channel = sourcePrefix + (received ? "_RECEIVED" : "_SENT");
      return new ParsedEntry(date, counterparty, channel, desc, amount);
    }

    return null;
  }

  private boolean isSummaryHeaderLine(String line) {
    String lower = line.toLowerCase(Locale.ROOT);
    return lower.startsWith("transaction statement")
        || lower.startsWith("date & time")
        || lower.startsWith("note:")
        || lower.startsWith("page ")
        || lower.contains(" - ") && (lower.contains("june") || lower.contains("november") || lower.contains("sent") && lower.contains("received"));
  }

  private boolean isNonTransactionDesc(String desc) {
    String lower = desc.toLowerCase(Locale.ROOT);
    return lower.contains("opening balance")
        || lower.contains("closing balance")
        || lower.contains("total ")
        || lower.startsWith("sent ")
        || lower.startsWith("received ");
  }

  private String detectSourcePrefix(String text) {
    String lower = text.toLowerCase(Locale.ROOT);
    if (lower.contains("google pay") || lower.contains("upi transaction id")) {
      return "GPAY";
    }
    if (lower.contains("paytm")) {
      return "PAYTM";
    }
    if (lower.contains("phonepe")) {
      return "PHONEPE";
    }
    return "PDF";
  }

  private String detectMethod(String details, String sourcePrefix) {
    String upper = details.toUpperCase(Locale.ROOT);
    if (upper.contains("UPI") || "GPAY".equals(sourcePrefix) || "PHONEPE".equals(sourcePrefix)) {
      return "UPI";
    }
    if (upper.contains("CARD") || upper.contains("VISA") || upper.contains("MASTERCARD")) {
      return "CARD";
    }
    if (upper.contains("WALLET")) {
      return "WALLET";
    }
    if (upper.contains("NEFT") || upper.contains("IMPS") || upper.contains("RTGS") || upper.contains("NETBANK")) {
      return "NETBANKING";
    }
    return "UNKNOWN";
  }

  private LocalDate parseDate(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String clean = raw.trim().replaceAll("\\s+", " ");
    for (DateTimeFormatter fmt : DATE_FORMATTERS) {
      try {
        return LocalDate.parse(clean, fmt);
      } catch (Exception ignored) {
        // Try next formatter
      }
    }
    return null;
  }

  private LocalTime parseTimeOrDefault(String raw, LocalTime fallback) {
    String normalized = raw.trim().toUpperCase(Locale.ENGLISH).replaceAll("\\s+", " ");
    for (DateTimeFormatter fmt : TIME_FORMATTERS) {
      try {
        return LocalTime.parse(normalized, fmt);
      } catch (Exception ignored) {
        // Try next formatter
      }
    }
    return fallback;
  }

  private BigDecimal parseRupees(String raw) {
    try {
      return new BigDecimal(raw.replace(",", "").trim());
    } catch (Exception ex) {
      return null;
    }
  }

  private String syntheticId(LocalDate date, String counterparty, BigDecimal amount, int lineNum) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest((date + "|" + counterparty + "|" + amount + "|" + lineNum).getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder("PDF-");
      for (int i = 0; i < 6; i++) {
        sb.append(String.format("%02X", digest[i]));
      }
      return sb.toString();
    } catch (Exception ex) {
      return "PDF-ROW-" + lineNum;
    }
  }

  private String truncate(String val, int maxLen) {
    if (val == null || val.length() <= maxLen) {
      return val;
    }
    return val.substring(0, maxLen);
  }
}
