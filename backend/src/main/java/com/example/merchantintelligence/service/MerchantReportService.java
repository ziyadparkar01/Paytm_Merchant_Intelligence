package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.PaymentMixPayload.FailureGroup;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMeasurementResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantAlertService.MerchantAlert;
import com.example.merchantintelligence.service.WeeklyIntelligenceService.FailureCauseSummary;
import com.example.merchantintelligence.service.WeeklyIntelligenceService.MethodShareItem;
import com.example.merchantintelligence.service.WeeklyIntelligenceService.ProviderShareItem;
import com.example.merchantintelligence.service.WeeklyIntelligenceService.WeeklySummaryResponse;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exports a deterministic, 100% local, PII-free 10-section (A-J) Merchant Intelligence PDF report
 * using Apache PDFBox. Zero external LLM/Gemini calls and zero raw transaction tables or customer PII.
 */
@Service
public class MerchantReportService {

  private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  private static final Color NAVY = new Color(23, 45, 80);          // #172D50
  private static final Color TEXT_DARK = new Color(37, 43, 53);     // #252B35
  private static final Color TEXT_MUTED = new Color(104, 115, 134); // #687386
  private static final Color BORDER_SUBTLE = new Color(229, 232, 237); // #E5E8ED
  private static final Color BG_LIGHT = new Color(246, 247, 249);   // #F6F7F9
  private static final Color BG_WHITE = Color.WHITE;
  private static final Color BADGE_SYNTH_BG = new Color(253, 246, 234);
  private static final Color BADGE_SYNTH_FG = new Color(166, 106, 22);
  private static final Color BADGE_INFO_BG = new Color(238, 244, 250);
  private static final Color BADGE_INFO_FG = new Color(53, 106, 154);

  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final ConsentService consentService;
  private final MerchantFeatureExtractor featureExtractor;
  private final CopilotService copilotService;
  private final MerchantAlertService alertService;
  private final ImpactWorkflowService impactWorkflowService;
  private final WeeklyIntelligenceService weeklyIntelligenceService;

  public MerchantReportService(
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      CopilotService copilotService,
      MerchantAlertService alertService,
      ImpactWorkflowService impactWorkflowService) {
    this(userRepo, txRepo, consentService, featureExtractor, copilotService,
        alertService, impactWorkflowService, null);
  }

  @Autowired
  public MerchantReportService(
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      CopilotService copilotService,
      MerchantAlertService alertService,
      ImpactWorkflowService impactWorkflowService,
      WeeklyIntelligenceService weeklyIntelligenceService) {
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor;
    this.copilotService = copilotService;
    this.alertService = alertService;
    this.impactWorkflowService = impactWorkflowService;
    this.weeklyIntelligenceService = weeklyIntelligenceService;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public byte[] exportPdfReport(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    boolean isSynthetic = mid != null && mid.startsWith("SYNTH_");

    List<Transaction> collections = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid)
        .stream()
        .filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t))
        .toList();
    isSynthetic = isSynthetic || collections.stream().anyMatch(Transaction::isPanelSample);
    MerchantFeatures f = featureExtractor.extract(collections);
    List<MerchantAlert> alerts = alertService.evaluateLedger(mid, collections);
    List<CopilotRecommendationResponse> recs = copilotService.listRecommendations(ownerSub);
    var current = recs.isEmpty() ? new ImpactWorkflowService.CurrentImpact(null, null)
        : impactWorkflowService.currentImpact(ownerSub, recs.get(0).id());

    WeeklySummaryResponse weekly = resolveWeeklySummary(ownerSub, user, mid, isSynthetic, collections, alerts);

    return renderReport(user, isSynthetic, collections, f, alerts, recs, current, weekly,
        copilotService.computeLedgerMetrics(collections));
  }

  private WeeklySummaryResponse resolveWeeklySummary(
      String ownerSub,
      MerchantUser user,
      String mid,
      boolean isSynthetic,
      List<Transaction> collections,
      List<MerchantAlert> alerts) {
    if (weeklyIntelligenceService != null) {
      return weeklyIntelligenceService.summarizeLedger(ownerSub, user, mid, isSynthetic, collections, alerts);
    }
    WeeklyIntelligenceService fallback = new WeeklyIntelligenceService(
        txRepo, null, userRepo, alertService, consentService, featureExtractor);
    return fallback.buildSummary(user, mid, isSynthetic, collections, List.of(), alerts);
  }

  private byte[] renderReport(
      MerchantUser user,
      boolean isSynthetic,
      List<Transaction> collections,
      MerchantFeatures f,
      List<MerchantAlert> alerts,
      List<CopilotRecommendationResponse> recs,
      ImpactWorkflowService.CurrentImpact current,
      WeeklySummaryResponse weekly,
      CopilotService.LedgerMetrics ledger) {

    CopilotRecommendationResponse latestRec = recs.isEmpty() ? null : recs.get(0);
    ImpactMeasurementResponse latestImpact = current.measurement();
    long unknownOutcomes = collections.stream().filter(tx -> "UNKNOWN".equalsIgnoreCase(tx.getStatus())).count();
    boolean noOutcomes = unknownOutcomes > 0 && unknownOutcomes == collections.size();
    boolean stale = latestRec != null && !matchesLedger(latestRec, ledger, f);
    boolean supported = latestRec != null && !stale
        && ("VALID".equals(latestRec.reliabilityStatus()) || "LOW_CONFIDENCE".equals(latestRec.reliabilityStatus()));

    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      PdfComposer pdf = new PdfComposer(doc, isSynthetic);

      // Cover / Title Header on Page 1
      pdf.drawTopBanner(
          safeAscii(user.getMerchantName()),
          formatWindow(weekly.periodStart(), weekly.periodEnd(), f.observedDays()),
          weekly.dataFreshnessLabel(),
          isSynthetic);

      // A. Executive Summary
      pdf.sectionHeading("A. Executive Summary");
      String originNote = isSynthetic
          ? "SYNTHETIC DEMONSTRATION DATA - this workspace includes example transactions for prototype evaluation."
          : "UPLOADED WORKSPACE LEDGER - computed locally from consented merchant batch uploads.";
      pdf.calloutBox(originNote, isSynthetic ? BADGE_SYNTH_BG : BG_LIGHT, isSynthetic ? BADGE_SYNTH_FG : TEXT_DARK);
      pdf.paragraph("Sections A-C cover the main receipt ledger. Follow-up uploads are excluded and evaluated separately in section H.", TEXT_MUTED);
      if (unknownOutcomes > 0) {
        pdf.paragraph(unknownOutcomes + " receipts lack a payment outcome. Rates use reported statuses only. "
            + "A statement entry does not confirm settlement.", TEXT_MUTED);
      }
      pdf.keyValueTable(List.of(
          new String[] {"Workspace / Merchant", safeAscii(user.getMerchantName())},
          new String[] {"Reporting Period", formatWindow(weekly.periodStart(), weekly.periodEnd(), f.observedDays())},
          new String[] {"Transactions / Success Rate",
              collections.isEmpty() || noOutcomes ? collections.size() + " txns | rates unavailable" : weekly.acceptance().transactionCount() + " txns | "
                  + formatPct(weekly.acceptance().successRatePct()) + " success | "
                  + formatPct(weekly.acceptance().failureRatePct()) + " failure"},
          new String[] {"Successful Digital Volume", noOutcomes ? "Unavailable" : formatInr(weekly.acceptance().successfulVolumeInr())},
          new String[] {"Primary Recommended Next Step",
              stale ? "Run analysis again after the ledger change." : weekly.recommendedNextAction() != null ? safeAscii(weekly.recommendedNextAction().title()) : "N/A"}
      ));

      if (noOutcomes) {
        pdf.sectionHeading("Statement limitations");
        pdf.paragraph("Upload a payment export with explicit success and failure statuses before evaluating "
            + "provider share, payment friction, settlement, forecasts or interventions.", TEXT_DARK);
        pdf.finishWithPageNumbers();
        doc.save(baos);
        return baos.toByteArray();
      }

      // B. Transaction Overview
      pdf.sectionHeading("B. Transaction Overview (PII-Free Aggregates)");
      if (collections.isEmpty()) {
        pdf.paragraph("No collection transactions uploaded in this workspace yet. Zero raw customer or reference rows are included.", TEXT_MUTED);
      } else {
        pdf.alignedTable(
            new String[] {"Aggregate Metric", "Observed Value", "Notes"},
            new float[] {210f, 130f, 175f},
            new int[] {0, 1, 0},
            List.of(
                new String[] {"Total Receipt Transactions", String.valueOf(weekly.acceptance().transactionCount()),
                    weekly.acceptance().successfulCount() + " success, " + weekly.acceptance().failedCount() + " failed/dropped"},
                new String[] {"Successful Payment Volume", formatInr(weekly.acceptance().successfulVolumeInr()),
                    "Attempted: " + formatInr(weekly.acceptance().attemptedVolumeInr())},
                new String[] {"Avg successful payment", formatInr(weekly.acceptance().avgTicketInr()),
                    "P90 ticket: " + formatInr(BigDecimal.valueOf(f.p90TicketInr()))},
                new String[] {"High-Ticket (>INR 2,000) Fail Rate",
                    weekly.acceptance().highTicketFailureRatePct() != null
                        ? formatPct(weekly.acceptance().highTicketFailureRatePct())
                        : "N/A",
                    f.highTicketFailedCount() + " failed / " + Math.round(f.highTicketOver2kCount()) + " attempts"},
                new String[] {"Pending Settlement Balance (net)",
                    weekly.failuresAndSettlements().settlementDataObserved()
                        ? formatInr(weekly.failuresAndSettlements().pendingSettlementInr())
                        : "N/A",
                    weekly.failuresAndSettlements().settlementDataObserved()
                        ? weekly.failuresAndSettlements().pendingSettlementCount() + " pending, "
                            + weekly.failuresAndSettlements().discrepancyCount() + " discrepancies or unmatched"
                        : "Settlement fields absent in upload"}
            ));
      }

      // C. Payment Mix Analysis
      pdf.sectionHeading("C. Payment Mix Analysis");
      var mix = weekly.paymentMix();
      pdf.paragraph(safeAscii(mix.summaryNote()), TEXT_DARK);
      pdf.keyValueTable(List.of(
          new String[] {"UPI vs Non-UPI (attempts)", formatPct(mix.upiSharePct()) + " UPI / " + formatPct(mix.nonUpiSharePct()) + " Non-UPI"},
          new String[] {"Provider coverage (successful value)", formatPct(mix.providerAttributionCoveragePct()) + " explicitly classified"},
          new String[] {"Paytm share of classified value",
              mix.paytmShareAvailable() && mix.paytmSharePct() != null
                  ? formatPct(mix.paytmSharePct())
                  : "N/A"},
          new String[] {"Other share of classified value",
              mix.otherKnownProviderSharePct() != null ? formatPct(mix.otherKnownProviderSharePct()) : "N/A"}
      ));
      if (!mix.methodBreakdown().isEmpty()) {
        List<String[]> methodRows = new ArrayList<>();
        for (MethodShareItem m : mix.methodBreakdown()) {
          methodRows.add(new String[] {safeAscii(m.method()), String.valueOf(m.txCount()), formatInr(m.volumeInr()), formatPct(m.sharePct())});
        }
        pdf.alignedTable(
            new String[] {"Payment Method", "Attempts", "Attempted (INR)", "Attempt share"},
            new float[] {185f, 80f, 150f, 100f},
            new int[] {0, 1, 1, 1},
            methodRows);
      }
      if (!mix.providerDistribution().isEmpty()) {
        List<String[]> provRows = new ArrayList<>();
        for (ProviderShareItem p : mix.providerDistribution()) {
          if (p.txCount() == 0) continue;
          provRows.add(new String[] {safeAscii(p.provider()), String.valueOf(p.txCount()), formatInr(p.volumeInr()), formatPct(p.sharePct())});
        }
        pdf.alignedTable(
            new String[] {"Payment Provider", "Attempts", "Attempted (INR)", "Attempt share"},
            new float[] {185f, 80f, 150f, 100f},
            new int[] {0, 1, 1, 1},
            provRows);
      }
      if (!alerts.isEmpty()) {
        for (MerchantAlert a : alerts) {
          if ("PAYMENT_MIX_SHIFT".equals(a.alertKey()) || "FAILURE_RATE_SPIKE".equals(a.alertKey()) || "SETTLEMENT_DELAY".equals(a.alertKey())) {
            pdf.bullet("[" + safeAscii(a.severity()) + "] " + safeAscii(a.title()) + ": " + safeAscii(a.evidenceSummary()));
          }
        }
      }

      if (!collections.isEmpty()) {
        var split = CaptureHoldAnalysis.summarize(collections);
        pdf.ensureSpace(split.unclassified().count() > 0 ? 116f : 96f);
        pdf.sectionHeading("Capture & Hold | Failed payments above " + formatInr(split.thresholdInr()));
        if (split.failedCount() == 0) {
          pdf.paragraph("No failures above the threshold were recorded in the main receipt ledger.", TEXT_MUTED);
        } else {
          List<String[]> rows = new ArrayList<>();
          if (split.capture().count() > 0) rows.add(failureRow("Capture / other providers", split.capture()));
          if (split.hold().count() > 0) rows.add(failureRow("Hold / Paytm", split.hold()));
          if (split.unclassified().count() > 0) rows.add(failureRow("Provider unknown", split.unclassified()));
          pdf.alignedTable(
              new String[] {"Review area", "Failed attempts", "Attempted value", "Bank timeouts", "UPI limits"},
              new float[] {147f, 88f, 108f, 90f, 82f}, new int[] {0, 1, 1, 1, 1}, rows);
          pdf.paragraph(split.failedCount() + " failed attempts across all methods, totalling "
              + formatInr(split.failedAmountInr()) + ". These amounts do not establish lost sales or recoverable revenue.", TEXT_MUTED);
        }
      }

      if (mix.shareTrend() != null) {
        var trend = mix.shareTrend();
        pdf.ensureSpace(46f);
        pdf.paragraph("Hold Signal - observed Paytm share trend: " + safeAscii(trend.status())
            + (trend.changePp() == null ? "" : String.format(Locale.ROOT, " (%+.2f pp)", trend.changePp()))
            + ". " + safeAscii(trend.evidenceSummary()), TEXT_DARK);
        pdf.paragraph(safeAscii(trend.disclosure()), TEXT_MUTED);
      }

      // Payment-Flow Intelligence (independent from Method and Provider)
      pdf.ensureSpace(85f);
      pdf.sectionHeading("Payment flows across all receipt amounts");
      Map<String, long[]> flowCounts = new java.util.LinkedHashMap<>();
      for (Transaction t : collections) {
        String fl = t.getPaymentFlow();
        long[] pair = flowCounts.computeIfAbsent(fl, k -> new long[2]);
        pair[0]++;
        if ("SUCCESS".equalsIgnoreCase(t.getStatus())) pair[1]++;
      }
      if (!flowCounts.isEmpty()) {
        List<String[]> flowRows = new ArrayList<>();
        for (var entry : flowCounts.entrySet()) {
          long tot = entry.getValue()[0];
          long ok = entry.getValue()[1];
          String okRate = tot >= 3 ? formatPct(ok * 100.0 / tot) : "N/A (<3 txns)";
          flowRows.add(new String[] {safeAscii(entry.getKey()), String.valueOf(tot), okRate});
        }
        pdf.alignedTable(
            new String[] {"Payment Flow", "Transactions", "Success Rate"},
            new float[] {220f, 120f, 175f},
            new int[] {0, 1, 1},
            flowRows);
      }

      // D. Merchant Segmentation & Analytics
      pdf.ensureSpace(140f);
      pdf.sectionHeading("D. Merchant Segmentation & Analytics");
      if (stale) {
        pdf.paragraph("The main ledger changed since the last analysis. Run analysis again for current model estimates.", TEXT_MUTED);
      } else if (latestRec == null) {
        pdf.paragraph("No Tribuo ML analysis run recorded yet for this workspace. Run Business Analysis in AI Copilot to compute segment, anomaly score, opportunity class, and 30-day conformal forecast.", TEXT_MUTED);
      } else {
        pdf.alignedTable(
            new String[] {"Analytics Dimension", "Observed / Modeled Result", "Reliability / Context"},
            new float[] {170f, 170f, 175f},
            new int[] {0, 0, 0},
            List.of(
                new String[] {"Tribuo ML Segment", safeAscii(orNa(latestRec.mlSegment())), "K-Means standardized cohort"},
                new String[] {"Behavioral Anomaly",
                    !supported ? "Withheld" : (latestRec.anomalyDetected() ? "DETECTED" : "No flag")
                        + String.format(Locale.ROOT, " (score %.3f)", latestRec.anomalyScore()),
                    "One-Class SVM distance"},
                new String[] {"Opportunity Classification",
                    supported ? safeAscii(orNa(latestRec.opportunityType())) : "Withheld",
                    "Model class, not calibrated certainty"},
                new String[] {"30-Day Volume Forecast",
                    supported ? formatInr(latestRec.projected30dVolumeInr()) : "Withheld",
                    supported && latestRec.forecastLowerInr() != null && latestRec.forecastUpperInr() != null
                        ? "Estimated range: " + formatInr(latestRec.forecastLowerInr()) + " - " + formatInr(latestRec.forecastUpperInr())
                        : "Range unavailable"},
                new String[] {"Prediction Reliability",
                    safeAscii(orNa(latestRec.reliabilityStatus())),
                    "Data quality: " + safeAscii(orNa(latestRec.dataQualityStatus()))}
            ));
      }

      // E. Commercial Opportunity Assessment
      pdf.sectionHeading("E. Commercial Opportunity Assessment");
      if (collections.isEmpty()) {
        pdf.paragraph("No receipt transactions available.", TEXT_MUTED);
      } else {
        pdf.paragraph("UPI amounts use the last 30 calendar days ending on the latest receipt date. Exposure counts successful payments. At-risk volume counts failed attempts only.", TEXT_MUTED);
        pdf.alignedTable(
            new String[] {"Commercial Metric", "Value", "Interpretation"},
            new float[] {195f, 130f, 190f},
            new int[] {0, 1, 0},
            List.of(
                new String[] {"Monthly UPI Volume", formatInr(ledger.monthlyUpiVolume()),
                    ledger.eligibleAbove1L() ? "At or above INR 1,00,000" : "Below INR 1,00,000 threshold"},
                new String[] {"Large UPI (>INR 2,000) Exposure", formatInr(ledger.largeUpiVolume()),
                    ledger.largeUpiCount() + " transaction(s)"},
                new String[] {"At-Risk High-Ticket Volume", formatInr(ledger.atRiskVolume()),
                    ledger.atRiskCount() + " transaction(s) flagged"},
                new String[] {"Monthly benefit scenario",
                    supported
                        ? formatInr(latestRec.projectedRetainedMonthlyInr()) : "Withheld",
                    supported
                        ? "Optimistic case; conservative and base scenarios disclosed below"
                        : "Requires a supported analysis"}
            ));
        if (supported) {
          pdf.paragraph("Action for review: " + safeAscii(orNa(latestRec.actionTitle()))
              + ". Forecasts use synthetic training data. The estimated range has no guaranteed coverage.", TEXT_MUTED);
          pdf.paragraph(MerchantIntelligenceEngine.benefitAssumption(latestRec.recommendationCategory())
              + " This is hypothetical and does not establish recoverable revenue.", TEXT_MUTED);
        }
      }

      // F. MDR Scenario Analysis
      pdf.sectionHeading("F. MDR Scenario Analysis");
      pdf.calloutBox(
          "ASSUMPTION NOTICE: MDR figures below are modeled / hypothetical policy scenarios only — not live Paytm commercial pricing quotes or contractual terms.",
          BG_LIGHT, NAVY);
      if (collections.isEmpty()) {
        pdf.alignedTable(
            new String[] {"MDR Scenario Parameter", "Current / Baseline", "Proposed / Hypothetical"},
            new float[] {215f, 150f, 150f},
            new int[] {0, 1, 1},
            List.of(
                new String[] {"Policy Scenario Rate (UPI > INR 2,000)", "0.00% (0 bps)", "N/A"},
                new String[] {"Eligible Volume (INR)", "N/A", "N/A"},
                new String[] {"Estimated Monthly MDR Cost (INR)", "N/A", "N/A"},
                new String[] {"Custom Simulator Inputs (Processing / GST)", "N/A", "N/A (use UI Simulator)"}
            ));
      } else {
        pdf.alignedTable(
            new String[] {"MDR Scenario Parameter", "Zero-fee assumption", "Illustrative scenario"},
            new float[] {215f, 150f, 150f},
            new int[] {0, 1, 1},
            List.of(
                new String[] {"Eligibility (>=INR 1L/mo UPI)", ledger.eligibleAbove1L() ? "Eligible" : "Not Eligible",
                    ledger.eligibleAbove1L() ? "Eligible" : "N/A"},
                new String[] {"Eligible >INR 2,000 UPI Volume", formatInr(ledger.largeUpiVolume()), formatInr(ledger.largeUpiVolume())},
                new String[] {"Policy MDR Rate Assumption", "0.00% (0 bps)", "0.30% (30 bps hypothetical)"},
                new String[] {"Projected Monthly MDR Impact", formatInr(BigDecimal.ZERO), formatInr(ledger.projectedMdrCost())},
                new String[] {"User-Entered Custom Simulator Inputs", "N/A", "N/A (interactive simulator)"}
            ));
      }

      // G. Recommendation & Intervention History
      pdf.sectionHeading("G. Recommendation & Intervention History");
      if (recs.isEmpty()) {
        pdf.paragraph("No recommendations or merchant decisions have been recorded yet.", TEXT_MUTED);
      } else {
        List<String[]> recRows = new ArrayList<>();
        for (CopilotRecommendationResponse r : recs.stream().limit(6).toList()) {
          recRows.add(new String[] {
              "#" + r.id(),
              safeAscii(orNa(r.recommendationCategory())).replace('_', ' '),
              safeAscii(orNa(r.actionTitle())),
              safeAscii(orNa(r.riskLevel())),
              safeAscii(orNa(r.status())),
              r.decidedAt() != null ? r.decidedAt().format(TS_FMT) : "Pending"
          });
        }
        pdf.alignedTable(
            new String[] {"ID", "Category", "Action", "Risk", "Status", "Decided"},
            new float[] {52f, 108f, 138f, 44f, 91f, 82f},
            new int[] {0, 0, 0, 0, 0, 0},
            recRows);
      }

      // Weekly Intelligence Digest
      pdf.bullet("Approved or completed actions in this workspace: " + weekly.approvedOrCompletedCount());

      // H. Before / After Impact
      pdf.ensureSpace(latestImpact == null ? 165f : 440f);
      pdf.sectionHeading("H. Before / After Impact");
      pdf.calloutBox(
          "Observed differences between ledgers cannot prove the action caused a change or guarantee future revenue.",
          BADGE_INFO_BG, BADGE_INFO_FG);
      if (latestRec != null) {
        pdf.paragraph("Current recommendation #" + latestRec.id() + " | " + safeAscii(latestRec.status()), TEXT_MUTED);
      }
      if (latestImpact == null) {
        pdf.paragraph(current.batchId() == null
            ? "No follow-up measurement for the current recommendation. Activate an approved action and upload a later ledger."
            : "Follow-up batch " + current.batchId() + " uploaded. Select Measure Before/After Impact to compare it.", TEXT_MUTED);
      } else {
        pdf.keyValueTable(List.of(
            new String[] {"Comparability Status",
                safeAscii(latestImpact.comparability() != null ? latestImpact.comparability().status() : "N/A")},
            new String[] {"Intervention Status / Post Batch",
                (latestImpact.intervention() != null ? safeAscii(orNa(latestImpact.intervention().interventionStatus())) : "N/A")
                    + " | Post Batch: "
                    + (latestImpact.intervention() != null ? safeAscii(orNa(latestImpact.intervention().postBatchId())) : "N/A")},
            new String[] {"Interpretation Headline",
                latestImpact.interpretation() != null ? safeAscii(orNa(latestImpact.interpretation().overallHeadline())) : "N/A"}
        ));
        if (latestImpact.intervention() != null && latestImpact.intervention().measurementStart() != null
            && latestImpact.intervention().measurementEnd() != null) {
          pdf.paragraph("Follow-up period: " + latestImpact.intervention().measurementStart().format(TS_FMT)
              + " to " + latestImpact.intervention().measurementEnd().format(TS_FMT), TEXT_MUTED);
        }
        if (latestImpact.comparability() != null) {
          if (latestImpact.comparability().blockingReasons() != null) {
            for (String reason : latestImpact.comparability().blockingReasons()) pdf.bullet(reason);
          }
          if (latestImpact.comparability().warnings() != null) {
            for (String warning : latestImpact.comparability().warnings()) pdf.bullet(warning);
          }
        }
        if (latestImpact.metrics() != null && !latestImpact.metrics().isEmpty()) {
          List<String[]> impRows = new ArrayList<>();
          for (ImpactMetricDelta d : latestImpact.metrics()) {
            String base = d.available() ? formatMetric(d.baselineValue(), d.unit()) : "N/A";
            String post = d.available() ? formatMetric(d.postValue(), d.unit()) : "N/A";
            String delta = "N/A";
            if (d.available()) {
              if (d.percentagePointDiff() != null) {
                delta = String.format(Locale.ROOT, "%+.2f pp", d.percentagePointDiff());
              } else if (d.pctDiff() != null) {
                delta = String.format(Locale.ROOT, "%+.2f%%", d.pctDiff());
              }
            }
            impRows.add(new String[] {safeAscii(d.label()), base, post, delta, safeAscii(orNa(d.direction()))});
          }
          pdf.alignedTable(
              new String[] {"Metric", "Baseline", "Post", "Delta", "Direction"},
              new float[] {145f, 95f, 95f, 85f, 95f},
              new int[] {0, 1, 1, 1, 0},
              impRows);
        }
        if (latestImpact.forecastVsActual() != null) {
          var fva = latestImpact.forecastVsActual();
          pdf.paragraph("Forecast comparison: " + safeAscii(orNa(fva.explanation())), TEXT_DARK);
        }
      }

      // I. Suggested Next Steps
      pdf.sectionHeading("I. Suggested Next Steps");
      if (!stale && weekly.recommendedNextAction() != null) {
        pdf.calloutBox(
            "Primary Next Action (" + safeAscii(weekly.recommendedNextAction().category()) + "): "
                + safeAscii(weekly.recommendedNextAction().title()) + " - "
                + safeAscii(weekly.recommendedNextAction().rationale()),
            BG_LIGHT, NAVY);
      }
      if (!weekly.failuresAndSettlements().topFailureReasons().isEmpty()) {
        for (FailureCauseSummary fc : weekly.failuresAndSettlements().topFailureReasons()) {
          pdf.bullet("Investigate failure cause '" + safeAscii(fc.reason()) + "': "
              + fc.count() + " failed order(s) totaling " + formatInr(fc.failedVolumeInr()) + ".");
        }
      } else {
        pdf.bullet("Continue uploading weekly transaction batches to track acceptance trends and provider mix shifts.");
      }

      // J. Methodology & Limitations
      pdf.sectionHeading("J. Methodology & Limitations");
      String modelVer = latestRec != null ? orNa(latestRec.modelVersion()) : "N/A";
      pdf.alignedTable(
          new String[] {"Governance / Quality Item", "Observed Value / Disclosure"},
          new float[] {195f, 320f},
          new int[] {0, 0},
          List.of(
              new String[] {"ML Model & Calculation Version",
                  "Tribuo Ensemble v" + safeAscii(modelVer) + " | Impact Calc v" + MerchantImpactMeasurementService.CALCULATION_VERSION},
              new String[] {"Missing Data Counters",
                  String.format(Locale.ROOT, "Missing timestamps: %d | Missing settled_at: %d | Invalid amounts: %d | Duplicates: %d",
                      f.missingTimestampCount(), f.missingSettledAtCount(), f.invalidAmountCount(), f.duplicateTransactionCount())},
              new String[] {"Provider coverage (successful value)",
                  formatPct(mix.providerAttributionCoveragePct()) + " classified; " + formatPct(mix.unknownProviderSharePct()) + " UNKNOWN"},
              new String[] {"Synthetic / Prototype Label",
                  isSynthetic
                      ? "Synthetic demo ledger and synthetic model training data"
                      : "UPLOADED_WORKSPACE_LEDGER (ML trained on synthetic cohorts; zero live Paytm MID calls)"},
              new String[] {"Settlement and ticket amounts",
                  "Pending subtracts recorded fees. Ticket averages include all attempts."}
          ));

      pdf.calloutBox("Forecasts and fees are estimates. Only the merchant can approve an action.", BG_LIGHT, NAVY);

      pdf.finishWithPageNumbers();
      doc.save(baos);
      return baos.toByteArray();
    } catch (IOException ex) {
      throw new IllegalStateException("Failed to render PDF report.", ex);
    }
  }

  private String[] failureRow(String label, FailureGroup group) {
    return new String[] {label, String.valueOf(group.count()), formatInr(group.amountInr()),
        String.valueOf(group.bankTimeouts()), String.valueOf(group.upiLimits())};
  }

  private static boolean matchesLedger(CopilotRecommendationResponse rec, CopilotService.LedgerMetrics ledger,
      MerchantFeatures features) {
    var history = rec.historicalComparison();
    return (history == null || (history.priorTxCount() == features.priorWindowTxCount()
        && history.recentTxCount() == features.recentWindowTxCount()))
        && rec.monthlyUpiVolume() != null && ledger.monthlyUpiVolume().compareTo(rec.monthlyUpiVolume()) == 0
        && rec.largeUpiVolume() != null && ledger.largeUpiVolume().compareTo(rec.largeUpiVolume()) == 0
        && rec.atRiskVolume() != null && ledger.atRiskVolume().compareTo(rec.atRiskVolume()) == 0
        && ledger.atRiskCount() == rec.atRiskCount() && ledger.largeUpiCount() == rec.largeUpiCount();
  }

  private String formatWindow(LocalDateTime start, LocalDateTime end, int observedDays) {
    if (start == null && end == null) {
      return "No transactions uploaded (0 days)";
    }
    String s = start != null ? start.format(TS_FMT) : "N/A";
    String e = end != null ? end.format(TS_FMT) : "N/A";
    return s + " to " + e + " (" + observedDays + " day(s))";
  }

  private String formatInr(BigDecimal val) {
    if (val == null) return "N/A";
    DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.US);
    DecimalFormat df = new DecimalFormat("#,##0.00", sym);
    return "INR " + df.format(val);
  }

  private String formatPct(double pct) {
    if (!Double.isFinite(pct)) return "N/A";
    return String.format(Locale.ROOT, "%.1f%%", pct);
  }

  private String formatMetric(BigDecimal val, String unit) {
    if (val == null) return "N/A";
    String u = unit == null ? "" : unit.toUpperCase(Locale.ROOT);
    if ("TXNS".equals(u)) return val.stripTrailingZeros().toPlainString();
    if ("INR".equals(u) || "INR/DAY".equals(u) || "CURRENCY".equals(u)) return formatInr(val);
    if ("%".equals(u) || "PCT".equals(u)) return String.format(Locale.ROOT, "%.2f%%", val.doubleValue());
    if ("HOURS".equals(u) || "HRS".equals(u)) return String.format(Locale.ROOT, "%.2f hrs", val.doubleValue());
    return val.toPlainString();
  }

  private String orNa(String s) {
    return (s == null || s.isBlank()) ? "N/A" : s;
  }

  private static String safeAscii(String input) {
    if (input == null) return "";
    return input.replace("₹", "INR ")
        .replace("→", "->")
        .replace("–", "-")
        .replace("—", "-")
        .replace("≤", "<=")
        .replace("≥", ">=")
        .replaceAll("[^\\x20-\\x7E]", " ")
        .replaceAll("\\s+", " ")
        .trim();
  }


  /**
   * Stateful PDFBox page composer handling clean white layouts, navy headings,
   * aligned tables, automatic page breaks, and two-pass "Page X of Y" footers.
   */
  private static final class PdfComposer {
    private static final float PAGE_W = PDRectangle.A4.getWidth();
    private static final float PAGE_H = PDRectangle.A4.getHeight();
    private static final float MARGIN_X = 40f;
    private static final float CONTENT_W = PAGE_W - 2 * MARGIN_X;
    private static final float TOP_Y = PAGE_H - 42f;
    private static final float BOTTOM_LIMIT = 58f;

    private final PDDocument doc;
    private final boolean synthetic;
    private final PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
    private final PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    private PDPage currentPage;
    private PDPageContentStream cs;
    private float y;

    PdfComposer(PDDocument doc, boolean synthetic) throws IOException {
      this.doc = doc;
      this.synthetic = synthetic;
      newPage(false);
    }

    private void newPage(boolean drawRunningHeader) throws IOException {
      if (cs != null) {
        cs.close();
      }
      currentPage = new PDPage(PDRectangle.A4);
      doc.addPage(currentPage);
      cs = new PDPageContentStream(doc, currentPage);
      // White background
      cs.setNonStrokingColor(BG_WHITE);
      cs.addRect(0, 0, PAGE_W, PAGE_H);
      cs.fill();
      y = TOP_Y;

      if (drawRunningHeader) {
        cs.setFont(bold, 8.5f);
        cs.setNonStrokingColor(NAVY);
        drawText("PAYTM MERCHANT INTELLIGENCE - ACTION & IMPACT REPORT", MARGIN_X, y);
        if (synthetic) {
          drawText("SYNTHETIC DEMONSTRATION DATA", MARGIN_X + CONTENT_W - 145f, y);
        }
        y -= 6f;
        drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, BORDER_SUBTLE, 0.7f);
        y -= 14f;
      }
    }

    private void ensureSpace(float neededHeight) throws IOException {
      if (y - neededHeight < BOTTOM_LIMIT) {
        newPage(true);
      }
    }

    void drawTopBanner(
        String merchantName,
        String period,
        String freshness,
        boolean isSynthetic) throws IOException {
      float bannerH = 74f;
      ensureSpace(bannerH + 12f);

      // Navy top bar
      cs.setNonStrokingColor(NAVY);
      cs.addRect(MARGIN_X, y - 34f, CONTENT_W, 34f);
      cs.fill();

      cs.setNonStrokingColor(BG_WHITE);
      cs.setFont(bold, 12.5f);
      drawText("PAYTM MERCHANT INTELLIGENCE - EXECUTIVE REPORT (SECTIONS A-J)", MARGIN_X + 10f, y - 21f);

      // Metadata light card below header
      cs.setNonStrokingColor(BG_LIGHT);
      cs.addRect(MARGIN_X, y - bannerH, CONTENT_W, 40f);
      cs.fill();
      cs.setStrokingColor(BORDER_SUBTLE);
      cs.addRect(MARGIN_X, y - bannerH, CONTENT_W, 40f);
      cs.stroke();

      cs.setFont(bold, 8.5f);
      cs.setNonStrokingColor(TEXT_DARK);
      drawText("Merchant: " + truncateStr(merchantName, 48), MARGIN_X + 10f, y - 48f);

      cs.setFont(regular, 8f);
      cs.setNonStrokingColor(TEXT_MUTED);
      drawText("Period: " + period + " | Generated: " + LocalDateTime.now().format(TS_FMT), MARGIN_X + 10f, y - 60f);
      drawText(truncateStr(freshness, 92), MARGIN_X + 10f, y - 70f);

      if (isSynthetic) {
        float badgeW = 165f;
        float bx = MARGIN_X + CONTENT_W - badgeW - 8f;
        float by = y - 54f;
        cs.setNonStrokingColor(BADGE_SYNTH_BG);
        cs.addRect(bx, by, badgeW, 15f);
        cs.fill();
        cs.setStrokingColor(BADGE_SYNTH_FG);
        cs.addRect(bx, by, badgeW, 15f);
        cs.stroke();
        cs.setNonStrokingColor(BADGE_SYNTH_FG);
        cs.setFont(bold, 7.5f);
        drawText("SYNTHETIC DEMONSTRATION DATA", bx + 8f, by + 4.5f);
      }

      y -= (bannerH + 14f);
    }

    void sectionHeading(String title) throws IOException {
      ensureSpace(68f);
      y -= 4f;
      cs.setNonStrokingColor(NAVY);
      cs.setFont(bold, 10.5f);
      drawText(safeAscii(title), MARGIN_X, y);
      y -= 4f;
      drawLine(MARGIN_X, y, MARGIN_X + CONTENT_W, y, NAVY, 1.0f);
      y -= 12f;
    }

    void paragraph(String text, Color color) throws IOException {
      List<String> lines = wrapText(safeAscii(text), regular, 8.5f, CONTENT_W);
      for (String line : lines) {
        ensureSpace(12f);
        cs.setFont(regular, 8.5f);
        cs.setNonStrokingColor(color);
        drawText(line, MARGIN_X, y);
        y -= 11.5f;
      }
      y -= 2f;
    }

    void bullet(String text) throws IOException {
      List<String> lines = wrapText(safeAscii(text), regular, 8.5f, CONTENT_W - 14f);
      for (int i = 0; i < lines.size(); i++) {
        ensureSpace(12f);
        cs.setFont(regular, 8.5f);
        cs.setNonStrokingColor(TEXT_DARK);
        drawText((i == 0 ? "- " : "  ") + lines.get(i), MARGIN_X + 6f, y);
        y -= 11.5f;
      }
    }

    void calloutBox(String text, Color bg, Color fg) throws IOException {
      List<String> lines = wrapText(safeAscii(text), bold, 8.2f, CONTENT_W - 18f);
      float boxH = lines.size() * 11f + 10f;
      ensureSpace(boxH + 6f);

      cs.setNonStrokingColor(bg);
      cs.addRect(MARGIN_X, y - boxH + 8f, CONTENT_W, boxH);
      cs.fill();
      cs.setNonStrokingColor(fg);
      cs.addRect(MARGIN_X, y - boxH + 8f, 3f, boxH);
      cs.fill();

      float cy = y - 4f;
      cs.setFont(bold, 8.2f);
      cs.setNonStrokingColor(fg);
      for (String line : lines) {
        drawText(line, MARGIN_X + 9f, cy);
        cy -= 11f;
      }
      y -= (boxH + 4f);
    }

    void keyValueTable(List<String[]> pairs) throws IOException {
      alignedTable(
          new String[] {"Dimension", "Observed Value"},
          new float[] {175f, CONTENT_W - 175f},
          new int[] {0, 0},
          pairs);
    }

    void alignedTable(
        String[] headers,
        float[] colWidths,
        int[] rightAlign,
        List<String[]> rows) throws IOException {
      float headerH = 16f;
      ensureSpace(headerH + 18f);

      // Header row
      cs.setNonStrokingColor(NAVY);
      cs.addRect(MARGIN_X, y - headerH + 4f, CONTENT_W, headerH);
      cs.fill();

      float x = MARGIN_X;
      cs.setFont(bold, 8f);
      cs.setNonStrokingColor(BG_WHITE);
      for (int c = 0; c < headers.length; c++) {
        String h = fitCell(safeAscii(headers[c]), bold, 8f, colWidths[c] - 8f);
        if (rightAlign[c] == 1) {
          float w = textWidth(bold, 8f, h);
          drawText(h, x + colWidths[c] - w - 5f, y - 8f);
        } else {
          drawText(h, x + 5f, y - 8f);
        }
        x += colWidths[c];
      }
      y -= headerH;

      for (int r = 0; r < rows.size(); r++) {
        String[] row = rows.get(r);
        List<List<String>> cellLines = new ArrayList<>();
        int maxLines = 1;
        for (int c = 0; c < colWidths.length; c++) {
          String cell = c < row.length ? safeAscii(row[c]) : "";
          List<String> lines = wrapText(cell, regular, 8f, colWidths[c] - 10f);
          cellLines.add(lines);
          maxLines = Math.max(maxLines, lines.size());
        }
        float rowH = Math.max(14.5f, 6f + maxLines * 9.5f);
        if (y - rowH < BOTTOM_LIMIT) {
          newPage(true);
          // Repeat table header on new page
          cs.setNonStrokingColor(NAVY);
          cs.addRect(MARGIN_X, y - headerH + 4f, CONTENT_W, headerH);
          cs.fill();
          float hx = MARGIN_X;
          cs.setFont(bold, 8f);
          cs.setNonStrokingColor(BG_WHITE);
          for (int c = 0; c < headers.length; c++) {
            String h = fitCell(safeAscii(headers[c]), bold, 8f, colWidths[c] - 8f);
            if (rightAlign[c] == 1) {
              float w = textWidth(bold, 8f, h);
              drawText(h, hx + colWidths[c] - w - 5f, y - 8f);
            } else {
              drawText(h, hx + 5f, y - 8f);
            }
            hx += colWidths[c];
          }
          y -= headerH;
        }

        if (r % 2 == 1) {
          cs.setNonStrokingColor(BG_LIGHT);
          cs.addRect(MARGIN_X, y - rowH + 4f, CONTENT_W, rowH);
          cs.fill();
        }
        drawLine(MARGIN_X, y - rowH + 4f, MARGIN_X + CONTENT_W, y - rowH + 4f, BORDER_SUBTLE, 0.4f);

        float rx = MARGIN_X;
        cs.setFont(regular, 8f);
        cs.setNonStrokingColor(TEXT_DARK);
        for (int c = 0; c < colWidths.length; c++) {
          for (int lineIndex = 0; lineIndex < cellLines.get(c).size(); lineIndex++) {
            String line = cellLines.get(c).get(lineIndex);
            if (rightAlign[c] == 1) {
              float w = textWidth(regular, 8f, line);
              drawText(line, rx + colWidths[c] - w - 5f, y - 7.5f - lineIndex * 9.5f);
            } else {
              drawText(line, rx + 5f, y - 7.5f - lineIndex * 9.5f);
            }
          }
          rx += colWidths[c];
        }
        y -= rowH;
      }
      y -= 8f;
    }

    void finishWithPageNumbers() throws IOException {
      if (cs != null) {
        cs.close();
        cs = null;
      }
      int total = doc.getNumberOfPages();
      for (int i = 0; i < total; i++) {
        PDPage page = doc.getPage(i);
        try (PDPageContentStream footer = new PDPageContentStream(
            doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
          footer.setStrokingColor(BORDER_SUBTLE);
          footer.setLineWidth(0.6f);
          footer.moveTo(MARGIN_X, 40f);
          footer.lineTo(MARGIN_X + CONTENT_W, 40f);
          footer.stroke();

          footer.setFont(regular, 7.5f);
          footer.setNonStrokingColor(TEXT_MUTED);
          footer.beginText();
          footer.newLineAtOffset(MARGIN_X, 28f);
          footer.showText("PII-Free Merchant Intelligence | Batch Snapshot (Not Continuous Live Monitoring)");
          footer.endText();

          String pageLabel = "Page " + (i + 1) + " of " + total;
          float pw = textWidth(regular, 7.5f, pageLabel);
          footer.beginText();
          footer.newLineAtOffset(MARGIN_X + CONTENT_W - pw, 28f);
          footer.showText(pageLabel);
          footer.endText();
        }
      }
    }

    private void drawText(String text, float x, float yPos) throws IOException {
      cs.beginText();
      cs.newLineAtOffset(x, yPos);
      cs.showText(text);
      cs.endText();
    }

    private void drawLine(float x1, float y1, float x2, float y2, Color color, float width) throws IOException {
      cs.setStrokingColor(color);
      cs.setLineWidth(width);
      cs.moveTo(x1, y1);
      cs.lineTo(x2, y2);
      cs.stroke();
    }

    private float textWidth(PDType1Font font, float size, String text) throws IOException {
      return font.getStringWidth(text) / 1000f * size;
    }

    private String fitCell(String text, PDType1Font font, float size, float maxWidth) throws IOException {
      if (textWidth(font, size, text) <= maxWidth) return text;
      String t = text;
      while (t.length() > 3 && textWidth(font, size, t + "...") > maxWidth) {
        t = t.substring(0, t.length() - 1);
      }
      return t.length() <= 3 ? t : t + "...";
    }

    private List<String> wrapText(String text, PDType1Font font, float size, float maxWidth) throws IOException {
      if (text.isEmpty()) return List.of("");
      List<String> out = new ArrayList<>();
      String[] words = text.split(" ");
      StringBuilder line = new StringBuilder();
      for (String w : words) {
        String candidate = line.isEmpty() ? w : line + " " + w;
        if (textWidth(font, size, candidate) <= maxWidth) {
          line = new StringBuilder(candidate);
        } else {
          if (!line.isEmpty()) {
            out.add(line.toString());
            line = new StringBuilder(w);
          } else {
            out.add(fitCell(w, font, size, maxWidth));
            line = new StringBuilder();
          }
        }
      }
      if (!line.isEmpty()) {
        out.add(line.toString());
      }
      return out;
    }

    private String truncateStr(String s, int max) {
      if (s == null) return "";
      return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
    }
  }
}
