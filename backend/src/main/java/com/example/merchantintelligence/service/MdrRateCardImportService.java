package com.example.merchantintelligence.service;

import com.example.merchantintelligence.model.MdrRateCard;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.PaymentFlow;
import com.example.merchantintelligence.repository.MdrRateCardRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validated MDR rate-card CSV importer and approval workflow.
 * Never automatically applies an uploaded rate card to a real merchant, never invents rates,
 * and labels non-authorized/demo rate cards as ILLUSTRATIVE SYNTHETIC COMMERCIAL ASSUMPTIONS.
 */
@Service
public class MdrRateCardImportService {

  public static final String ILLUSTRATIVE_LABEL = "ILLUSTRATIVE SYNTHETIC COMMERCIAL ASSUMPTIONS";
  private static final BigDecimal MAX_MDR_BPS = new BigDecimal("1000");
  private static final Set<String> ALLOWED_METHODS = Set.of("UPI", "CARD", "DEBIT_CARD", "CREDIT_CARD", "NETBANKING", "WALLET");

  public record RateCardImportResult(
      int importedCount,
      int rejectedCount,
      List<String> errors,
      String provenanceLabel,
      List<MdrRateCard> rateCards
  ) {
  }

  private final MdrRateCardRepository repo;
  private final MerchantUserRepository userRepo;
  private final ConsentService consentService;
  private final String adminEmail;

  public MdrRateCardImportService(
      MdrRateCardRepository repo,
      MerchantUserRepository userRepo,
      ConsentService consentService,
      @Value("${app.admin.email:ziyadparkar01@gmail.com}") String adminEmail) {
    this.repo = repo;
    this.userRepo = userRepo;
    this.consentService = consentService;
    this.adminEmail = adminEmail == null ? "" : adminEmail.trim().toLowerCase(Locale.ROOT);
  }

  @Transactional
  public RateCardImportResult importCsv(String ownerSub, MultipartFile file) {
    consentService.requireActiveConsent(ownerSub);
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("MDR rate-card CSV file is empty.");
    }
    try (BufferedReader reader = new BufferedReader(
        new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
      return importLines(ownerSub, reader);
    } catch (IOException ex) {
      throw new IllegalArgumentException("Unable to read rate-card CSV: " + ex.getMessage());
    }
  }

  @Transactional
  public RateCardImportResult importLines(String ownerSub, BufferedReader reader) throws IOException {
    String headerLine = reader.readLine();
    if (headerLine == null || headerLine.isBlank()) {
      throw new IllegalArgumentException("Rate-card CSV header row is missing.");
    }
    String[] headers = headerLine.replace("\uFEFF", "").split(",", -1);
    Map<String, Integer> cols = new HashMap<>();
    for (int i = 0; i < headers.length; i++) {
      cols.put(headers[i].trim().toLowerCase(Locale.ROOT), i);
    }
    requireCol(cols, "rate_card_id");
    requireCol(cols, "version");
    requireCol(cols, "merchant_category");
    requireCol(cols, "payment_method");
    requireCol(cols, "payment_flow");
    requireCol(cols, "mdr_bps");
    requireCol(cols, "effective_from");
    requireCol(cols, "rate_source");

    boolean isAdmin = isAdminUser(ownerSub);
    List<MdrRateCard> existingForOwner = repo.findByOwnerSubOrderByCreatedAtDesc(ownerSub);
    Set<String> seenKeys = new HashSet<>();
    List<MdrRateCard> toSave = new ArrayList<>();
    List<String> errors = new ArrayList<>();
    int rejected = 0;
    int lineNum = 1;
    LocalDateTime now = LocalDateTime.now();

    String line;
    while ((line = reader.readLine()) != null) {
      lineNum++;
      if (line.isBlank()) continue;
      String[] cells = line.split(",", -1);
      try {
        String cardId = reqVal(cells, cols.get("rate_card_id"), "rate_card_id");
        String version = reqVal(cells, cols.get("version"), "version");
        String key = cardId + "::" + version;
        if (!seenKeys.add(key) || repo.findByRateCardIdAndVersion(cardId, version).isPresent()) {
          throw new IllegalArgumentException("Duplicate rate_card_id/version: " + key);
        }
        String category = reqVal(cells, cols.get("merchant_category"), "merchant_category").toUpperCase(Locale.ROOT);
        String method = reqVal(cells, cols.get("payment_method"), "payment_method").toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(method)) {
          throw new IllegalArgumentException("Unsupported payment_method: " + method);
        }
        String rawFlow = reqVal(cells, cols.get("payment_flow"), "payment_flow");
        PaymentFlow flow = PaymentFlow.parseExplicit(rawFlow);
        if (flow == PaymentFlow.UNKNOWN && !"UNKNOWN".equalsIgnoreCase(rawFlow)) {
          throw new IllegalArgumentException("Unsupported payment_flow: " + rawFlow);
        }
        BigDecimal mdrBps = parseNonNeg(reqVal(cells, cols.get("mdr_bps"), "mdr_bps"), "mdr_bps");
        if (mdrBps.compareTo(MAX_MDR_BPS) > 0) {
          throw new IllegalArgumentException("mdr_bps exceeds 1000 bps cap: " + mdrBps);
        }
        BigDecimal fixedFee = optDecimal(cells, cols.get("fixed_fee_inr"), "fixed_fee_inr");
        BigDecimal gstPct = optDecimal(cells, cols.get("gst_rate_pct"), "gst_rate_pct");
        LocalDate effFrom = LocalDate.parse(reqVal(cells, cols.get("effective_from"), "effective_from"));
        String rawTo = optVal(cells, cols.get("effective_to"));
        LocalDate effTo = rawTo.isBlank() ? null : LocalDate.parse(rawTo);
        if (effTo != null && effTo.isBefore(effFrom)) {
          throw new IllegalArgumentException("effective_to cannot precede effective_from");
        }
        String rateSource = reqVal(cells, cols.get("rate_source"), "rate_source");
        if (!isAdmin && rateSource.toUpperCase(Locale.ROOT).contains("OFFICIAL_PAYTM_PRICING")) {
          throw new AccessDeniedException("Only authorized internal users may upload official Paytm pricing.");
        }
        // Check overlapping active configurations for same owner + category + method + flow
        checkOverlap(existingForOwner, toSave, category, method, flow.name(), effFrom, effTo);

        String requestedStatus = optVal(cells, cols.get("approval_status")).toUpperCase(Locale.ROOT);
        String initialStatus = MdrRateCard.STATUS_PENDING_REVIEW.equals(requestedStatus)
            ? MdrRateCard.STATUS_PENDING_REVIEW
            : MdrRateCard.STATUS_DRAFT_IMPORTED;
        boolean synthetic = !isAdmin || rateSource.toUpperCase(Locale.ROOT).contains("SYNTHETIC")
            || rateSource.toUpperCase(Locale.ROOT).contains("ILLUSTRATIVE");

        toSave.add(new MdrRateCard(
            ownerSub, cardId, version, category, method, flow.name(),
            mdrBps, fixedFee, gstPct, effFrom, effTo,
            synthetic ? ILLUSTRATIVE_LABEL + " (" + rateSource + ")" : rateSource,
            initialStatus, synthetic, now));
      } catch (AccessDeniedException ex) {
        throw ex;
      } catch (Exception ex) {
        rejected++;
        errors.add("Row " + lineNum + ": " + ex.getMessage());
      }
    }

    List<MdrRateCard> saved = toSave.isEmpty() ? List.of() : repo.saveAll(toSave);
    return new RateCardImportResult(saved.size(), rejected, errors, ILLUSTRATIVE_LABEL, saved);
  }

  public List<MdrRateCard> listRateCards(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    return repo.findByOwnerSubOrderByCreatedAtDesc(ownerSub);
  }

  @Transactional
  public MdrRateCard transitionApproval(String ownerSub, Long id, String targetStatus) {
    consentService.requireActiveConsent(ownerSub);
    MdrRateCard card = repo.findById(id)
        .orElseThrow(() -> new IllegalArgumentException("Rate card not found: " + id));
    if (!ownerSub.equals(card.getOwnerSub()) && !isAdminUser(ownerSub)) {
      throw new AccessDeniedException("Rate card belongs to another workspace.");
    }
    String norm = targetStatus == null ? "" : targetStatus.trim().toUpperCase(Locale.ROOT);
    if (!Set.of(MdrRateCard.STATUS_PENDING_REVIEW, MdrRateCard.STATUS_APPROVED,
        MdrRateCard.STATUS_REJECTED, MdrRateCard.STATUS_SUPERSEDED).contains(norm)) {
      throw new IllegalArgumentException("Unsupported rate-card approval status: " + targetStatus);
    }
    if (MdrRateCard.STATUS_APPROVED.equals(norm) && !card.isSyntheticIllustrative() && !isAdminUser(ownerSub)) {
      throw new AccessDeniedException("Only authorized internal roles can approve non-synthetic pricing.");
    }
    LocalDateTime now = LocalDateTime.now();
    if (MdrRateCard.STATUS_APPROVED.equals(norm)) {
      List<MdrRateCard> sameBucket = repo.findByOwnerSubAndMerchantCategoryAndPaymentMethodAndPaymentFlow(
          card.getOwnerSub(), card.getMerchantCategory(), card.getPaymentMethod(), card.getPaymentFlow());
      for (MdrRateCard other : sameBucket) {
        if (!other.getId().equals(card.getId()) && MdrRateCard.STATUS_APPROVED.equals(other.getApprovalStatus())) {
          other.transitionStatus(MdrRateCard.STATUS_SUPERSEDED, ownerSub, now);
          repo.save(other);
        }
      }
    }
    card.transitionStatus(norm, ownerSub, now);
    return repo.save(card);
  }

  public boolean isAdminUser(String ownerSub) {
    if (ownerSub == null || adminEmail.isBlank()) return false;
    return userRepo.findByGoogleSub(ownerSub)
        .map(MerchantUser::getEmail)
        .map(e -> e.trim().toLowerCase(Locale.ROOT).equals(adminEmail))
        .orElse(false);
  }

  private void checkOverlap(
      List<MdrRateCard> existing,
      List<MdrRateCard> batch,
      String category,
      String method,
      String flow,
      LocalDate from,
      LocalDate to) {
    List<MdrRateCard> combined = new ArrayList<>(existing);
    combined.addAll(batch);
    for (MdrRateCard c : combined) {
      if (MdrRateCard.STATUS_REJECTED.equals(c.getApprovalStatus())
          || MdrRateCard.STATUS_SUPERSEDED.equals(c.getApprovalStatus())) {
        continue;
      }
      if (!category.equals(c.getMerchantCategory())
          || !method.equals(c.getPaymentMethod())
          || !flow.equals(c.getPaymentFlow())) {
        continue;
      }
      LocalDate cEnd = c.getEffectiveTo() != null ? c.getEffectiveTo() : LocalDate.MAX;
      LocalDate nEnd = to != null ? to : LocalDate.MAX;
      if (!from.isAfter(cEnd) && !c.getEffectiveFrom().isAfter(nEnd)) {
        throw new IllegalArgumentException(
            "Overlapping effective date window with " + c.getRateCardId() + " v" + c.getVersion());
      }
    }
  }

  private void requireCol(Map<String, Integer> cols, String name) {
    if (!cols.containsKey(name)) {
      throw new IllegalArgumentException("Missing required CSV column: " + name);
    }
  }

  private String reqVal(String[] cells, Integer idx, String name) {
    String v = idx != null && idx < cells.length ? cells[idx].trim() : "";
    if (v.isBlank()) throw new IllegalArgumentException("Missing value for " + name);
    return v;
  }

  private String optVal(String[] cells, Integer idx) {
    return idx != null && idx < cells.length ? cells[idx].trim() : "";
  }

  private BigDecimal parseNonNeg(String raw, String field) {
    BigDecimal v = new BigDecimal(raw);
    if (v.compareTo(BigDecimal.ZERO) < 0) {
      throw new IllegalArgumentException(field + " must be >= 0");
    }
    return v;
  }

  private BigDecimal optDecimal(String[] cells, Integer idx, String field) {
    String raw = optVal(cells, idx);
    return raw.isBlank() ? null : parseNonNeg(raw, field);
  }
}
