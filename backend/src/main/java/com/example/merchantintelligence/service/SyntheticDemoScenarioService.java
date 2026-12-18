package com.example.merchantintelligence.service;

import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.PaymentProvider;
import com.example.merchantintelligence.model.ProviderSource;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
import com.example.merchantintelligence.repository.LifecycleAuditRepository;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.PostInterventionBatchRepository;
import com.example.merchantintelligence.repository.RecommendationBaselineSnapshotRepository;
import com.example.merchantintelligence.repository.RecommendationEvidenceRepository;
import com.example.merchantintelligence.repository.RecommendationImpactMeasurementRepository;
import com.example.merchantintelligence.repository.RecommendationInterventionRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deterministic, reproducible synthetic demonstration dataset generator and workspace loader
 * for Phase 4. Produces 5 distinct fictional merchant profiles plus paired post-intervention
 * CSV datasets (including improved, unfavourable/limited, and insufficient-data outcomes).
 * Clearly marked as Synthetic Demonstration Data; never touches non-synthetic workspaces.
 */
@Service
public class SyntheticDemoScenarioService {

  public static final long FIXED_SEED = 20261218L;
  public static final String DATA_ORIGIN_LABEL = "SYNTHETIC_DEMONSTRATION_DATA";

  public record DemoScenarioInfo(
      String key,
      String merchantName,
      String profileType,
      String summary,
      boolean hasPostInterventionCsv,
      String expectedPostOutcome,
      String dataLabel
  ) {
  }

  public record DemoLoadResult(
      String scenarioKey,
      String merchantId,
      String merchantName,
      int insertedTransactions,
      String dataLabel,
      boolean hasPostInterventionCsv,
      String message
  ) {
  }

  private static final List<DemoScenarioInfo> SCENARIOS = List.of(
      new DemoScenarioInfo(
          "HEALTHY_MERCHANT",
          "FreshBasket Kirana (Synthetic)",
          "Healthy Merchant",
          "45 txns over 28d, ~97.8% success, ~88% UPI, fast 16h settlements, ₹0 pending.",
          false,
          "NONE",
          DATA_ORIGIN_LABEL
      ),
      new DemoScenarioInfo(
          "PAYMENT_FAILURE_MERCHANT",
          "Metro Fashion & Footwear (Synthetic)",
          "Payment Failure Merchant",
          "48 txns over 28d with sharp failure spike (~27% recent fail rate on Cards/NetBanking & high tickets).",
          true,
          "OBSERVED_IMPROVEMENT",
          DATA_ORIGIN_LABEL
      ),
      new DemoScenarioInfo(
          "SETTLEMENT_DELAY_MERCHANT",
          "Sunrise Wholesale Pharma (Synthetic)",
          "Settlement Delay Merchant",
          "42 txns over 28d with ₹48,500+ pending settlement and ~62h average settlement delay.",
          true,
          "UNFAVOURABLE_OR_LIMITED",
          DATA_ORIGIN_LABEL
      ),
      new DemoScenarioInfo(
          "UPI_OPPORTUNITY_MERCHANT",
          "Urban Brew Cafe & Roasters (Synthetic)",
          "UPI Opportunity Merchant",
          "50 txns over 28d with ~44% non-UPI share, >₹40k/mo volume, and low failure drag.",
          false,
          "NONE",
          DATA_ORIGIN_LABEL
      ),
      new DemoScenarioInfo(
          "HIGH_TICKET_RISK_MERCHANT",
          "Apex Electronics Hub (Synthetic)",
          "High-Ticket Risk Merchant",
          "48 txns over 28d with >₹1L/mo UPI volume and elevated >₹2,000 failure rate.",
          true,
          "INSUFFICIENT_POST_DATA",
          DATA_ORIGIN_LABEL
      )
  );

  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final CopilotRecommendationRepository recRepo;
  private final RecommendationEvidenceRepository evidenceRepo;
  private final LifecycleAuditRepository auditRepo;
  private final RecommendationImpactMeasurementRepository impactRepo;
  private final PostInterventionBatchRepository postBatchRepo;
  private final RecommendationInterventionRepository interventionRepo;
  private final RecommendationBaselineSnapshotRepository baselineRepo;
  private final boolean demoResetEnabled;

  public SyntheticDemoScenarioService(
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      CopilotRecommendationRepository recRepo,
      RecommendationEvidenceRepository evidenceRepo,
      LifecycleAuditRepository auditRepo,
      RecommendationImpactMeasurementRepository impactRepo,
      PostInterventionBatchRepository postBatchRepo,
      RecommendationInterventionRepository interventionRepo,
      RecommendationBaselineSnapshotRepository baselineRepo,
      @Value("${app.demo.enabled:true}") boolean demoResetEnabled) {
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.recRepo = recRepo;
    this.evidenceRepo = evidenceRepo;
    this.auditRepo = auditRepo;
    this.impactRepo = impactRepo;
    this.postBatchRepo = postBatchRepo;
    this.interventionRepo = interventionRepo;
    this.baselineRepo = baselineRepo;
    this.demoResetEnabled = demoResetEnabled;
  }

  public List<DemoScenarioInfo> listScenarios() {
    return SCENARIOS;
  }

  public DemoScenarioInfo findScenario(String key) {
    if (key == null) {
      throw new IllegalArgumentException("Scenario key is required.");
    }
    String norm = key.trim().toUpperCase(Locale.ROOT);
    return SCENARIOS.stream()
        .filter(s -> s.key().equals(norm))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown synthetic demo scenario: " + key));
  }

  @Transactional
  public DemoLoadResult loadScenarioForUser(String ownerSub, String scenarioKey) {
    if (!demoResetEnabled) {
      throw new IllegalStateException("Synthetic demo loading is disabled in this environment.");
    }
    DemoScenarioInfo info = findScenario(scenarioKey);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));

    String targetMid = scenarioMerchantId(ownerSub, info.key());
    if (!targetMid.startsWith("SYNTH_")) {
      throw new IllegalStateException("Safety guard: demo reset can only target SYNTH_ workspaces.");
    }

    // Clean only this isolated synthetic scenario workspace (never touch real merchant IDs)
    impactRepo.deleteByMerchantId(targetMid);
    postBatchRepo.deleteByMerchantId(targetMid);
    interventionRepo.deleteByMerchantId(targetMid);
    baselineRepo.deleteByMerchantId(targetMid);
    txRepo.deleteByMerchantId(targetMid);
    recRepo.deleteByMerchantId(targetMid);

    // Anchor baseline window in past (ends 20 days ago) so any post-intervention upload after today
    // cleanly follows activation timestamp without date overlap.
    LocalDateTime anchorEnd = LocalDateTime.of(2026, 11, 20, 18, 0);
    List<Transaction> generated = generateBaselineTransactions(targetMid, info.key(), anchorEnd);
    txRepo.saveAll(generated);

    user.switchActiveMerchant(targetMid, info.merchantName());
    userRepo.save(user);

    return new DemoLoadResult(
        info.key(),
        targetMid,
        info.merchantName(),
        generated.size(),
        DATA_ORIGIN_LABEL,
        info.hasPostInterventionCsv(),
        "Loaded " + generated.size() + " deterministic synthetic transactions for " + info.merchantName() + "."
    );
  }

  public List<Transaction> generateBaselineTransactions(
      String merchantId,
      String scenarioKey,
      LocalDateTime anchorEnd) {
    String key = findScenario(scenarioKey).key();
    Random rng = new Random(FIXED_SEED ^ key.hashCode());
    List<Transaction> rows = new ArrayList<>();

    switch (key) {
      case "HEALTHY_MERCHANT" -> {
        for (int i = 0; i < 45; i++) {
          LocalDateTime ts = anchorEnd.minusDays(27 - (i * 27L / 44)).withHour(9 + (i % 11)).withMinute((i * 13) % 60);
          boolean failed = i == 22;
          boolean isUpi = i % 8 != 0; // ~87.5% UPI
          String method = isUpi ? "UPI" : "CARD";
          String channel = isUpi ? (i % 2 == 0 ? "PAYTM_UPI_QR" : "PAYTM_SOUNDBOX_UPI") : "DEBIT_CARD";
          BigDecimal amt = BigDecimal.valueOf(220 + rng.nextInt(540)).setScale(2, RoundingMode.HALF_UP);
          PaymentProvider prov = (i % 10 == 0) ? PaymentProvider.UNKNOWN
              : (i % 5 == 0 ? PaymentProvider.OTHER_UPI_PROVIDER : PaymentProvider.PAYTM);
          Transaction tx = buildTx(merchantId, "HLTH-" + (1000 + i), "Demo-Customer-" + (i % 15),
              method, channel, amt, failed ? "FAILED" : "SUCCESS",
              failed ? "NETWORK_TIMEOUT" : null,
              failed ? "NOT_APPLICABLE" : "SETTLED",
              ts, failed ? null : ts.plusHours(16), "BASE-HLTH");
          applySyntheticProvider(tx, prov, "GROCERY_KIRANA", "TIER_1");
          rows.add(tx);
        }
      }
      case "PAYMENT_FAILURE_MERCHANT" -> {
        for (int i = 0; i < 48; i++) {
          LocalDateTime ts = anchorEnd.minusDays(27 - (i * 27L / 47)).withHour(10 + (i % 10)).withMinute((i * 11) % 60);
          boolean secondHalf = i >= 24;
          boolean isCard = i % 3 == 0;
          boolean failed = secondHalf ? (i % 4 == 0 || (isCard && i % 2 == 0)) : (i == 9);
          String method = isCard ? "CARD" : "UPI";
          String channel = isCard ? "CREDIT_CARD" : "PAYTM_UPI_QR";
          BigDecimal amt = BigDecimal.valueOf(isCard ? 2300 + rng.nextInt(2100) : 700 + rng.nextInt(1500))
              .setScale(2, RoundingMode.HALF_UP);
          PaymentProvider prov = isCard ? PaymentProvider.OTHER_PROCESSOR
              : (i % 2 == 0 ? PaymentProvider.PAYTM : (i % 7 == 0 ? PaymentProvider.UNKNOWN : PaymentProvider.OTHER_UPI_PROVIDER));
          Transaction tx = buildTx(merchantId, "FAIL-" + (1000 + i), "Demo-Shopper-" + (i % 18),
              method, channel, amt, failed ? "FAILED" : "SUCCESS",
              failed ? (isCard ? "ISSUER_DECLINED" : "UPI_LIMIT_EXCEEDED") : null,
              failed ? "NOT_APPLICABLE" : "SETTLED",
              ts, failed ? null : ts.plusHours(22), "BASE-FAIL");
          applySyntheticProvider(tx, prov, "ELECTRONICS_RETAIL", "TIER_1");
          rows.add(tx);
        }
      }
      case "SETTLEMENT_DELAY_MERCHANT" -> {
        for (int i = 0; i < 42; i++) {
          LocalDateTime ts = anchorEnd.minusDays(27 - (i * 27L / 41)).withHour(8 + (i % 10)).withMinute((i * 17) % 60);
          boolean failed = (i == 11 || i == 31);
          boolean pending = !failed && i >= 28;
          boolean isUpi = i % 5 != 0;
          String method = isUpi ? "UPI" : "NETBANKING";
          String channel = isUpi ? "PAYTM_UPI_QR" : "NETBANKING";
          BigDecimal amt = BigDecimal.valueOf(2800 + rng.nextInt(2400)).setScale(2, RoundingMode.HALF_UP);
          String sStatus = failed ? "NOT_APPLICABLE" : (pending ? "PENDING_SETTLEMENT" : "SETTLED");
          LocalDateTime settledAt = (!failed && !pending) ? ts.plusHours(62) : null;
          PaymentProvider prov = !isUpi ? PaymentProvider.BANK_APPLICATION
              : (i % 4 == 0 ? PaymentProvider.PAYTM : (i % 6 == 0 ? PaymentProvider.UNKNOWN : PaymentProvider.OTHER_UPI_PROVIDER));
          Transaction tx = buildTx(merchantId, "SETL-" + (1000 + i), "Demo-Pharmacy-" + (i % 14),
              method, channel, amt, failed ? "FAILED" : "SUCCESS",
              failed ? "BANK_GATEWAY_TIMEOUT" : null,
              sStatus, ts, settledAt, "BASE-SETL");
          applySyntheticProvider(tx, prov, "PHARMACY_HEALTH", "TIER_2");
          rows.add(tx);
        }
      }
      case "UPI_OPPORTUNITY_MERCHANT" -> {
        for (int i = 0; i < 50; i++) {
          LocalDateTime ts = anchorEnd.minusDays(27 - (i * 27L / 49)).withHour(9 + (i % 12)).withMinute((i * 7) % 60);
          boolean failed = (i == 14 || i == 38);
          boolean nonUpi = (i % 9 < 4); // ~44% non-UPI
          String method = nonUpi ? (i % 2 == 0 ? "CARD" : "NETBANKING") : "UPI";
          String channel = "CARD".equals(method) ? "CREDIT_CARD" : ("NETBANKING".equals(method) ? "NETBANKING" : "GPAY_UPI");
          BigDecimal amt = BigDecimal.valueOf(1100 + rng.nextInt(900)).setScale(2, RoundingMode.HALF_UP);
          PaymentProvider prov = "CARD".equals(method) ? PaymentProvider.OTHER_PROCESSOR
              : ("NETBANKING".equals(method) ? PaymentProvider.BANK_APPLICATION
                  : (i % 5 == 0 ? PaymentProvider.PAYTM : PaymentProvider.OTHER_UPI_PROVIDER));
          Transaction tx = buildTx(merchantId, "UPIOP-" + (1000 + i), "Demo-Patron-" + (i % 20),
              method, channel, amt, failed ? "FAILED" : "SUCCESS",
              failed ? "CARD_AUTH_TIMEOUT" : null,
              failed ? "NOT_APPLICABLE" : "SETTLED",
              ts, failed ? null : ts.plusHours(18), "BASE-UPIOP");
          applySyntheticProvider(tx, prov, "FOOD_BEVERAGE", "TIER_1");
          rows.add(tx);
        }
      }
      case "HIGH_TICKET_RISK_MERCHANT" -> {
        for (int i = 0; i < 48; i++) {
          LocalDateTime ts = anchorEnd.minusDays(27 - (i * 27L / 47)).withHour(11 + (i % 9)).withMinute((i * 19) % 60);
          boolean highTicket = i % 3 != 0; // 32 high-ticket orders
          boolean failed = highTicket ? (i % 3 == 1 && i > 6) : (i == 3);
          String method = i % 7 == 0 ? "CARD" : "UPI";
          String channel = "UPI".equals(method) ? "PAYTM_UPI_QR" : "CREDIT_CARD";
          BigDecimal amt = BigDecimal.valueOf(highTicket ? 2600 + rng.nextInt(4500) : 450 + rng.nextInt(950))
              .setScale(2, RoundingMode.HALF_UP);
          // Demonstrates high UPI volume with predominantly UNKNOWN provider attribution (~67% unclassified)
          PaymentProvider prov = (i % 3 != 0) ? PaymentProvider.UNKNOWN
              : (i % 6 == 0 ? PaymentProvider.PAYTM : PaymentProvider.OTHER_UPI_PROVIDER);
          Transaction tx = buildTx(merchantId, "HTRK-" + (1000 + i), "Demo-Buyer-" + (i % 16),
              method, channel, amt, failed ? "FAILED" : "SUCCESS",
              failed ? (highTicket ? "UPI_LIMIT_EXCEEDED" : "NETWORK_ERROR") : null,
              failed ? "NOT_APPLICABLE" : "SETTLED",
              ts, failed ? null : ts.plusHours(20), "BASE-HTRK");
          applySyntheticProvider(tx, prov, "FURNITURE_HIGH_TICKET", "TIER_2");
          rows.add(tx);
        }
      }
      default -> throw new IllegalArgumentException("Unsupported scenario: " + scenarioKey);
    }

    return rows;
  }

  public String buildPostInterventionCsv(String scenarioKey) {
    DemoScenarioInfo info = findScenario(scenarioKey);
    if (!info.hasPostInterventionCsv()) {
      throw new IllegalArgumentException("Scenario " + info.key() + " does not define a post-intervention CSV.");
    }
    StringBuilder sb = new StringBuilder(
        "reference_id,customer_label,payment_method,payment_channel,payment_provider,provider_source,merchant_category,amount,status,failure_reason,settlement_status,transaction_time,settled_at\n");
    DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    LocalDateTime postStart = LocalDateTime.of(2030, 1, 1, 10, 0);

    switch (info.key()) {
      case "PAYMENT_FAILURE_MERCHANT" -> {
        // 14-day post-intervention batch showing observed improvement (only 1 failure out of 24 vs ~27% recent baseline)
        for (int i = 0; i < 24; i++) {
          LocalDateTime ts = postStart.plusDays(i * 13L / 23).plusHours(i % 8);
          boolean failed = (i == 17);
          String method = (i % 4 == 0) ? "CARD" : "UPI";
          String channel = "CARD".equals(method) ? "CREDIT_CARD" : "PAYTM_UPI_QR";
          String provider = "CARD".equals(method) ? "OTHER_PROCESSOR" : (i % 5 == 0 ? "OTHER_UPI_PROVIDER" : "PAYTM");
          int amt = "CARD".equals(method) ? (2200 + i * 75) : (950 + i * 60);
          sb.append(String.format(Locale.ROOT,
              "POST-FAIL-%d,Demo-Post-%d,%s,%s,%s,EXPLICIT_SOURCE,ELECTRONICS_RETAIL,%d.00,%s,%s,%s,%s,%s\n",
              1000 + i, i % 10, method, channel, provider, amt,
              failed ? "FAILED" : "SUCCESS",
              failed ? "ISSUER_DECLINED" : "",
              failed ? "NOT_APPLICABLE" : "SETTLED",
              ts.format(fmt),
              failed ? "" : ts.plusHours(18).format(fmt)));
        }
      }
      case "SETTLEMENT_DELAY_MERCHANT" -> {
        // Unfavourable / limited comparability outcome: 5-day window with higher failure rate and still-pending settlements
        for (int i = 0; i < 12; i++) {
          LocalDateTime ts = postStart.plusDays(i * 4L / 11).plusHours(i % 6);
          boolean failed = (i % 4 == 1);
          String provider = (i % 4 == 0) ? "PAYTM" : "OTHER_UPI_PROVIDER";
          int amt = 2600 + i * 110;
          sb.append(String.format(Locale.ROOT,
              "POST-SETL-%d,Demo-Post-%d,UPI,PAYTM_UPI_QR,%s,EXPLICIT_SOURCE,PHARMACY_HEALTH,%d.00,%s,%s,%s,%s,\n",
              1000 + i, i % 6, provider, amt,
              failed ? "FAILED" : "SUCCESS",
              failed ? "BANK_GATEWAY_TIMEOUT" : "",
              failed ? "NOT_APPLICABLE" : "PENDING_SETTLEMENT",
              ts.format(fmt)));
        }
      }
      case "HIGH_TICKET_RISK_MERCHANT" -> {
        // Insufficient post-intervention data (< 5 transactions) to demonstrate honest INSUFFICIENT_DATA reporting
        for (int i = 0; i < 3; i++) {
          LocalDateTime ts = postStart.plusDays(i);
          sb.append(String.format(Locale.ROOT,
              "POST-HTRK-%d,Demo-Post-%d,UPI,PAYTM_UPI_QR,UNKNOWN,UNCLASSIFIED,FURNITURE_HIGH_TICKET,%d.00,SUCCESS,,SETTLED,%s,%s\n",
              1000 + i, i, 3200 + i * 400, ts.format(fmt), ts.plusHours(16).format(fmt)));
        }
      }
      default -> throw new IllegalArgumentException("No post-intervention CSV for " + info.key());
    }
    return sb.toString();
  }

  public static String scenarioMerchantId(String ownerSub, String scenarioKey) {
    String tag = shortHash(ownerSub == null ? "anon" : ownerSub);
    return "SYNTH_" + scenarioKey.toUpperCase(Locale.ROOT) + "_" + tag;
  }

  private Transaction buildTx(
      String merchantId,
      String refSuffix,
      String customer,
      String method,
      String channel,
      BigDecimal amount,
      String status,
      String failureReason,
      String settlementStatus,
      LocalDateTime txTime,
      LocalDateTime settledAt,
      String batchId) {
    String uniqueRef = truncate(merchantId + "-" + refSuffix, 64);
    BigDecimal settledAmt = "SUCCESS".equals(status) ? amount : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    Transaction tx = new Transaction(
        merchantId,
        uniqueRef,
        customer,
        method,
        channel,
        amount,
        BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
        settledAmt,
        status,
        failureReason,
        settlementStatus,
        "SETTLED".equals(settlementStatus) ? batchId : null,
        txTime,
        settledAt
    );
    tx.setImportBatchId(batchId);
    return tx;
  }

  private void applySyntheticProvider(
      Transaction tx,
      PaymentProvider provider,
      String merchantCategory,
      String locationTier) {
    tx.setPaymentProvider(provider.name());
    tx.setProviderSource(provider == PaymentProvider.UNKNOWN
        ? ProviderSource.UNCLASSIFIED.name()
        : ProviderSource.EXPLICIT_SOURCE.name());
    tx.setProviderClassificationConfidence(provider == PaymentProvider.UNKNOWN ? "UNCLASSIFIED" : "HIGH");
    tx.setMerchantCategory(merchantCategory);
    tx.setMerchantLocationTier(locationTier);
  }

  private static String shortHash(String input) {
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
      return String.format("%02x%02x%02x", d[0], d[1], d[2]);
    } catch (Exception ex) {
      return Integer.toHexString(Math.abs(input.hashCode()));
    }
  }

  private String truncate(String val, int max) {
    return (val == null || val.length() <= max) ? val : val.substring(0, max);
  }
}
