package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMeasurementResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.CopilotRecommendation;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.CopilotRecommendationRepository;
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

  public byte[] exportPdfReport(String ownerSub) {
    consentService.requireActiveConsent(ownerSub);
    MerchantUser user = userRepo.findByGoogleSub(ownerSub)
        .orElseThrow(() -> new IllegalArgumentException("Authenticated user not found."));
    String mid = user.getActiveMerchantId();
    boolean isSynthetic = mid != null && mid.startsWith("SYNTH_");

    List<Transaction> collections = txRepo.findByMerchantIdOrderByTransactionTimeDesc(mid)
        .stream()
        .filter(t -> !isConsumerOutgoing(t))
        .toList();
    MerchantFeatures f = featureExtractor.extract(collections);
    List<MerchantAlert> alerts = alertService.evaluateAlerts(ownerSub);
    List<CopilotRecommendationResponse> recs = copilotService.listRecommendations(ownerSub);
    List<ImpactMeasurementResponse> impacts = impactWorkflowService.getImpactHistory(ownerSub);

    WeeklySummaryResponse weekly = resolveWeeklySummary(ownerSub, user, mid, isSynthetic, collections, alerts);

    return renderReport(user, mid, isSynthetic, collections, f, alerts, recs, impacts, weekly);
  }

  private WeeklySummaryResponse resolveWeeklySummary(
      String ownerSub,
      MerchantUser user,
      String mid,
      boolean isSynthetic,
      List<Transaction> collections,
      List<MerchantAlert> alerts) {
    if (weeklyIntelligenceService != null) {
      return weeklyIntelligenceService.getWeeklySummary(ownerSub);
    }
    WeeklyIntelligenceService fallback = new WeeklyIntelligenceService(
        txRepo, null, userRepo, alertService, consentService, featureExtractor);
    return fallback.buildSummary(user, mid, isSynthetic, collections, List.of(), alerts);
  }

  private byte[] renderReport(
      MerchantUser user,
      String mid,
      boolean isSynthetic,
      List<Transaction> collections,
      MerchantFeatures f,
      List<MerchantAlert> alerts,
      List<CopilotRecommendationResponse> recs,
      List<ImpactMeasurementResponse> impacts,
      WeeklySummaryResponse weekly) {

    CopilotRecommendationResponse latestRec = recs.isEmpty() ? null : recs.get(0);
    ImpactMeasurementResponse latestImpact = impacts.isEmpty() ? null : impacts.get(0);

    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      PdfComposer pdf = new PdfComposer(doc, isSynthetic);

      // Cover / Title Header on Page 1
      pdf.drawTopBanner(
          safeAscii(user.getMerchantName()),
          safeAscii(mid),
          formatWindow(weekly.periodStart(), weekly.periodEnd(), f.observedDays()),
          weekly.dataFreshnessLabel(),
          isSynthetic);

      // A. Executive Summary
      pdf.sectionHeading("A. Executive Summary");
      String originNote = isSynthetic
          ? "SYNTHETIC DEMONSTRATION DATA - generated locally for prototype evaluation, not live Paytm merchant data."
          : "UPLOADED WORKSPACE LEDGER - computed locally from consented merchant batch uploads.";
      pdf.calloutBox(originNote, isSynthetic ? BADGE_SYNTH_BG : BG_LIGHT, isSynthetic ? BADGE_SYNTH_FG : TEXT_DARK);
      pdf.keyValueTable(List.of(
          new String[] {"Workspace / Merchant", safeAscii(user.getMerchantName()) + " (" + safeAscii(mid) + ")"},
          new String[] {"Reporting Period", formatWindow(weekly.periodStart(), weekly.periodEnd(), f.observedDays())},
          new String[] {"Transactions / Success Rate",
              weekly.acceptance().transactionCount() + " txns | "
                  + formatPct(weekly.acceptance().successRatePct()) + " success | "
                  + formatPct(weekly.acceptance().failureRatePct()) + " failure"},
          new String[] {"Successful Digital Volume", formatInr(weekly.acceptance().successfulVolumeInr())},
          new String[] {"Primary Recommended Next Step",
              weekly.recommendedNextAction() != null ? safeAscii(weekly.recommendedNextAction().title()) : "N/A"}
      ));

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
                new String[] {"Average / P90 Ticket Size", formatInr(weekly.acceptance().avgTicketInr()),
                    "P90 ticket: " + formatInr(BigDecimal.valueOf(f.p90TicketInr()))},
                new String[] {"High-Ticket (>INR 2,000) Fail Rate",
                    weekly.acceptance().highTicketFailureRatePct() != null
                        ? formatPct(weekly.acceptance().highTicketFailureRatePct())
                        : "N/A",
                    Math.round(f.highTicketOver2kCount()) + " high-ticket order(s) observed"},
                new String[] {"Pending Settlement Balance",
                    weekly.failuresAndSettlements().settlementDataObserved()
                        ? formatInr(weekly.failuresAndSettlements().pendingSettlementInr())
                        : "N/A",
                    weekly.failuresAndSettlements().settlementDataObserved()
                        ? weekly.failuresAndSettlements().pendingSettlementCount() + " pending, "
                            + weekly.failuresAndSettlements().discrepancyCount() + " discrepancies"
                        : "Settlement fields absent in upload"}
            ));
      }

      // C. Payment Mix Analysis
      pdf.sectionHeading("C. Payment Mix Analysis");
      var mix = weekly.paymentMix();
      pdf.paragraph(safeAscii(mix.summaryNote()), TEXT_DARK);
      pdf.keyValueTable(List.of(
          new String[] {"UPI vs Non-UPI Share", formatPct(mix.upiSharePct()) + " UPI / " + formatPct(mix.nonUpiSharePct()) + " Non-UPI"},
          new String[] {"Provider Attribution Coverage", formatPct(mix.providerAttributionCoveragePct()) + " explicitly classified"},
          new String[] {"Paytm Provider Share",
              mix.paytmShareAvailable() && mix.paytmSharePct() != null
                  ? formatPct(mix.paytmSharePct())
                  : "N/A (coverage < " + Math.round(WeeklyIntelligenceService.MIN_PROVIDER_COVERAGE_PCT) + "%)"},
          new String[] {"Other Known / Unknown Share",
              (mix.otherKnownProviderSharePct() != null ? formatPct(mix.otherKnownProviderSharePct()) : "N/A")
                  + " other known | " + formatPct(mix.unknownProviderSharePct()) + " UNKNOWN"}
      ));
      if (!mix.methodBreakdown().isEmpty()) {
        List<String[]> methodRows = new ArrayList<>();
        for (MethodShareItem m : mix.methodBreakdown()) {
          methodRows.add(new String[] {safeAscii(m.method()), String.valueOf(m.txCount()), formatInr(m.volumeInr()), formatPct(m.sharePct())});
        }
        pdf.alignedTable(
            new String[] {"Payment Method", "Txns", "Volume (INR)", "Share"},
            new float[] {185f, 80f, 150f, 100f},
            new int[] {0, 1, 1, 1},
            methodRows);
      }
      if (!mix.providerDistribution().isEmpty()) {
        List<String[]> provRows = new ArrayList<>();
        for (ProviderShareItem p : mix.providerDistribution()) {
          provRows.add(new String[] {safeAscii(p.provider()), String.valueOf(p.txCount()), formatInr(p.volumeInr()), formatPct(p.sharePct())});
        }
        pdf.alignedTable(
            new String[] {"Payment Provider", "Txns", "Volume (INR)", "Share"},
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

      // Payment-Flow Intelligence (independent from Method and Provider)
      pdf.sectionHeading("Payment-Flow Intelligence (QR / POS / Link / PG)");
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
      pdf.sectionHeading("D. Merchant Segmentation & Analytics");
      if (latestRec == null) {
        pdf.paragraph("No Tribuo ML analysis run recorded yet for this workspace. Run Business Analysis in AI Copilot to compute segment, anomaly score, opportunity class, and 30-day conformal forecast.", TEXT_MUTED);
      } else {
        pdf.alignedTable(
            new String[] {"Analytics Dimension", "Observed / Modeled Result", "Reliability / Context"},
            new float[] {170f, 170f, 175f},
            new int[] {0, 0, 0},
            List.of(
                new String[] {"Tribuo ML Segment", safeAscii(orNa(latestRec.mlSegment())), "K-Means standardized cohort"},
                new String[] {"Behavioral Anomaly",
                    (latestRec.anomalyDetected() ? "DETECTED" : "NONE")
                        + String.format(Locale.ROOT, " (score %.3f)", latestRec.anomalyScore()),
                    "One-Class SVM distance"},
                new String[] {"Opportunity Classification",
                    safeAscii(orNa(latestRec.opportunityType())),
                    String.format(Locale.ROOT, "Confidence %.1f%%", latestRec.confidenceScore() * 100.0)},
                new String[] {"30-Day Volume Forecast",
                    formatInr(latestRec.projected30dVolumeInr()),
                    "80% band: " + formatInr(latestRec.forecastLowerInr()) + " - " + formatInr(latestRec.forecastUpperInr())},
                new String[] {"Prediction Reliability",
                    safeAscii(orNa(latestRec.reliabilityStatus())),
                    "Data quality: " + safeAscii(orNa(latestRec.dataQualityStatus()))}
            ));
      }

      // E. Commercial Opportunity Assessment
      pdf.sectionHeading("E. Commercial Opportunity Assessment");
      if (latestRec == null) {
        pdf.paragraph("Commercial opportunity scoring will appear after running AI Copilot analysis on at least 5 valid transactions.", TEXT_MUTED);
      } else {
        pdf.alignedTable(
            new String[] {"Commercial Metric", "Value", "Interpretation"},
            new float[] {195f, 130f, 190f},
            new int[] {0, 1, 0},
            List.of(
                new String[] {"Monthly UPI Volume", formatInr(latestRec.monthlyUpiVolume()),
                    latestRec.eligibleAbove1L() ? "Above INR 1,00,000 threshold" : "Below INR 1,00,000 threshold"},
                new String[] {"Large UPI (>INR 2,000) Exposure", formatInr(latestRec.largeUpiVolume()),
                    latestRec.largeUpiCount() + " transaction(s)"},
                new String[] {"At-Risk High-Ticket Volume", formatInr(latestRec.atRiskVolume()),
                    latestRec.atRiskCount() + " transaction(s) flagged"},
                new String[] {"Estimated Monthly Benefit", formatInr(latestRec.projectedRetainedMonthlyInr()),
                    "Modeled estimate only, not guaranteed"}
            ));
        pdf.paragraph("Assessment Summary: " + safeAscii(orNa(latestRec.merchantBenefitSummary())), TEXT_DARK);
        pdf.paragraph("Product Suitability & Dual-Party Economics: Recommended action " + safeAscii(orNa(latestRec.recommendedAction()))
            + " is constrained by compliance guardrails (no customer surcharges). Paytm benefit depends on retaining/growing eligible classified volume; actual MDR contribution requires an approved rate card and verified processing cost inputs.", TEXT_MUTED);
      }

      // F. MDR Scenario Analysis
      pdf.sectionHeading("F. MDR Scenario Analysis");
      pdf.calloutBox(
          "ASSUMPTION NOTICE: MDR figures below are modeled / hypothetical policy scenarios only — not live Paytm commercial pricing quotes or contractual terms.",
          BG_LIGHT, NAVY);
      if (latestRec == null) {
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
            new String[] {"MDR Scenario Parameter", "Current Baseline", "Announced Scenario (@0.30%)"},
            new float[] {215f, 150f, 150f},
            new int[] {0, 1, 1},
            List.of(
                new String[] {"Eligibility (>INR 1L/mo UPI)", latestRec.eligibleAbove1L() ? "Eligible" : "Not Eligible",
                    latestRec.eligibleAbove1L() ? "Eligible" : "N/A"},
                new String[] {"Eligible >INR 2,000 UPI Volume", formatInr(latestRec.largeUpiVolume()), formatInr(latestRec.largeUpiVolume())},
                new String[] {"Policy MDR Rate Assumption", "0.00% (0 bps)", "0.30% (30 bps hypothetical)"},
                new String[] {"Projected Monthly MDR Impact", formatInr(BigDecimal.ZERO), formatInr(latestRec.projectedMdrCost())},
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
              safeAscii(orNa(r.recommendationCategory())),
              safeAscii(truncate(orNa(r.actionTitle()), 36)),
              safeAscii(orNa(r.riskLevel())),
              safeAscii(orNa(r.status())),
              r.decidedAt() != null ? r.decidedAt().format(TS_FMT) : "Pending"
          });
        }
        pdf.alignedTable(
            new String[] {"ID", "Category", "Action", "Risk", "Status", "Decided"},
            new float[] {35f, 105f, 165f, 55f, 75f, 80f},
            new int[] {0, 0, 0, 0, 0, 0},
            recRows);
      }

      // H. Before / After Impact
      pdf.sectionHeading("H. Before / After Impact");
      pdf.calloutBox(
          "NON-CAUSAL DISCLAIMER: Before/after comparisons report observed ledger differences between uploaded batches only. They do NOT prove causal impact or guarantee future revenue.",
          BADGE_INFO_BG, BADGE_INFO_FG);
      if (latestImpact == null) {
        pdf.paragraph("No before/after impact measurement has been recorded yet. Approve an action and upload a post-intervention CSV to measure observed changes.", TEXT_MUTED);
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
          pdf.paragraph(fva.comparable()
              ? String.format(Locale.ROOT,
                  "Forecast vs Actual: Original 30d Forecast %s | Observed Post %s | Error %s (Model v%s).",
                  formatInr(fva.originalForecastInr()), formatInr(fva.observedPostResultInr()),
                  formatInr(fva.forecastErrorInr()), safeAscii(orNa(fva.modelVersion())))
              : "Forecast vs Actual: Not comparable (" + safeAscii(orNa(fva.explanation())) + ")", TEXT_DARK);
        }
      }

      // Weekly Intelligence Digest
      pdf.sectionHeading("Weekly Intelligence Review");
      pdf.bullet("Freshness: " + safeAscii(weekly.dataFreshnessLabel()) + " | Approved actions: " + weekly.approvedOrCompletedCount());
      if (weekly.periodComparison() != null && weekly.periodComparison().availabilityNote() != null) {
        pdf.bullet("Period comparison: " + safeAscii(weekly.periodComparison().availabilityNote()));
      }

      // I. Suggested Next Steps
      pdf.sectionHeading("I. Suggested Next Steps");
      if (weekly.recommendedNextAction() != null) {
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
      String modelVer = latestRec != null ? orNa(latestRec.modelVersion()) : "2.1.0";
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
              new String[] {"Provider Attribution Coverage",
                  formatPct(mix.providerAttributionCoveragePct()) + " classified; " + formatPct(mix.unknownProviderSharePct()) + " UNKNOWN"},
              new String[] {"Synthetic / Prototype Label",
                  isSynthetic
                      ? "SYNTHETIC_DEMONSTRATION_DATA (trained & demonstrated on synthetic merchant cohorts)"
                      : "UPLOADED_WORKSPACE_LEDGER (ML trained on synthetic cohorts; zero live Paytm MID calls)"},
              new String[] {"PII & Compliance Guarantee",
                  "Zero customer names, phone numbers, VPAs, account IDs, or raw reference IDs are exported in this PDF."}
          ));

      pdf.sectionHeading("How to read this report");
      pdf.paragraph("This is a consented batch snapshot. It describes uploaded payment records at the time shown on the cover; it does not monitor live transactions.", TEXT_DARK);
      pdf.bullet("Observed values come from the uploaded ledger and backend calculations. Missing source fields are reported as unavailable.");
      pdf.bullet("Forecasts, opportunity scores, and MDR scenarios are model estimates or explicit assumptions. They are not guaranteed revenue or live pricing terms.");
      pdf.bullet("An internal engagement status is not merchant approval. Any product action requires a separate merchant decision and an observed follow-up ledger to assess impact.");
      pdf.calloutBox("DECISION STANDARD: Review data quality and model reliability before acting. Unsupported profiles receive no automatic product recommendation.", BG_LIGHT, NAVY);

      pdf.finishWithPageNumbers();
      doc.save(baos);
      return baos.toByteArray();
    } catch (IOException ex) {
      throw new IllegalStateException("Failed to render PDF report.", ex);
    }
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
    if ("INR".equals(u) || "CURRENCY".equals(u)) return formatInr(val);
    if ("%".equals(u) || "PCT".equals(u)) return String.format(Locale.ROOT, "%.2f%%", val.doubleValue());
    if ("HOURS".equals(u) || "HRS".equals(u)) return String.format(Locale.ROOT, "%.2f hrs", val.doubleValue());
    return val.toPlainString();
  }

  private String orNa(String s) {
    return (s == null || s.isBlank()) ? "N/A" : s;
  }

  private String truncate(String s, int max) {
    if (s == null) return "";
    return s.length() <= max ? s : s.substring(0, Math.max(0, max - 3)) + "...";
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

  private boolean isConsumerOutgoing(Transaction t) {
    if (t == null || t.getPaymentChannel() == null) return false;
    String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
    return ch.endsWith("_PAID") || ch.endsWith("_DEBIT");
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
        String merchantId,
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
      drawText("Merchant: " + truncateStr(merchantName, 32) + " | ID: " + truncateStr(merchantId, 28), MARGIN_X + 10f, y - 48f);

      cs.setFont(regular, 8f);
      cs.setNonStrokingColor(TEXT_MUTED);
      drawText("Period: " + truncateStr(period, 42) + " | Generated: " + LocalDateTime.now().format(TS_FMT), MARGIN_X + 10f, y - 60f);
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
      ensureSpace(28f);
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
