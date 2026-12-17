package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.CopilotRecommendationResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMeasurementResponse;
import com.example.merchantintelligence.dto.ImpactMeasurementPayload.ImpactMetricDelta;
import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.ml.MerchantFeatures;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import com.example.merchantintelligence.service.MerchantAlertService.MerchantAlert;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.stereotype.Service;

/**
 * Exports a deterministic, PII-free Merchant Action & Impact PDF report using Apache PDFBox.
 * Covers merchant identity, reporting period, transaction summary, alerts, recommendations,
 * decisions, interventions, before/after comparison, forecast vs actual, and limitations.
 */
@Service
public class MerchantReportService {

  private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final MerchantUserRepository userRepo;
  private final TransactionRepository txRepo;
  private final ConsentService consentService;
  private final MerchantFeatureExtractor featureExtractor;
  private final CopilotService copilotService;
  private final MerchantAlertService alertService;
  private final ImpactWorkflowService impactWorkflowService;

  public MerchantReportService(
      MerchantUserRepository userRepo,
      TransactionRepository txRepo,
      ConsentService consentService,
      MerchantFeatureExtractor featureExtractor,
      CopilotService copilotService,
      MerchantAlertService alertService,
      ImpactWorkflowService impactWorkflowService) {
    this.userRepo = userRepo;
    this.txRepo = txRepo;
    this.consentService = consentService;
    this.featureExtractor = featureExtractor;
    this.copilotService = copilotService;
    this.alertService = alertService;
    this.impactWorkflowService = impactWorkflowService;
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

    List<String> lines = buildReportLines(user, mid, isSynthetic, collections, f, alerts, recs, impacts);
    return renderPdf(lines);
  }

  private List<String> buildReportLines(
      MerchantUser user,
      String mid,
      boolean isSynthetic,
      List<Transaction> collections,
      MerchantFeatures f,
      List<MerchantAlert> alerts,
      List<CopilotRecommendationResponse> recs,
      List<ImpactMeasurementResponse> impacts) {

    List<String> lines = new ArrayList<>();
    lines.add("PAYTM MERCHANT GROWTH COPILOT - ACTION & IMPACT REPORT");
    lines.add("Generated: " + LocalDateTime.now().format(TS_FMT)
        + (isSynthetic ? " | MODE: SYNTHETIC DEMONSTRATION DATA" : " | MODE: WORKSPACE LEDGER"));
    lines.add("------------------------------------------------------------------------");

    lines.add("1. MERCHANT IDENTITY");
    lines.add("Merchant Name: " + safeAscii(user.getMerchantName()) + " | Workspace ID: " + safeAscii(mid));
    lines.add("Data Origin: " + (isSynthetic ? "Synthetic Demonstration Data (not live Paytm customer data)" : "Uploaded Workspace Ledger"));

    lines.add("2. REPORTING PERIOD");
    if (collections.isEmpty()) {
      lines.add("No collection transactions uploaded in this workspace.");
    } else {
      LocalDateTime minT = collections.stream().map(Transaction::getTransactionTime).filter(t -> t != null).min(LocalDateTime::compareTo).orElse(null);
      LocalDateTime maxT = collections.stream().map(Transaction::getTransactionTime).filter(t -> t != null).max(LocalDateTime::compareTo).orElse(null);
      lines.add("Window: " + (minT != null ? minT.format(TS_FMT) : "N/A") + " to "
          + (maxT != null ? maxT.format(TS_FMT) : "N/A") + " (" + f.observedDays() + " day(s))");
    }

    lines.add("3. TRANSACTION SUMMARY (PII-FREE AGGREGATES)");
    lines.add(String.format(Locale.ROOT,
        "Transactions: %d | Successful Volume: INR %.2f | Avg Ticket: INR %.2f",
        f.transactionCount(), f.totalVolumeInr(), f.avgTicketInr()));
    lines.add(String.format(Locale.ROOT,
        "UPI Share: %.1f%% | Non-UPI Share: %.1f%% | Fail+Cancel Rate: %.1f%% | >INR 2000 Fail Rate: %.1f%%",
        f.upiCountShare() * 100.0, f.cardOtherShare() * 100.0,
        (f.failedShare() + f.cancelledAbandonedShare()) * 100.0, f.highTicketFailureRate() * 100.0));

    lines.add("4. DETECTED ISSUES & ALERTS");
    for (MerchantAlert a : alerts) {
      lines.add("[" + a.severity() + "] " + safeAscii(a.title()) + " - " + safeAscii(a.evidenceSummary()));
    }

    lines.add("5. EVIDENCE-BACKED RECOMMENDATIONS & 6. MERCHANT DECISIONS");
    if (recs.isEmpty()) {
      lines.add("No recommendations generated yet.");
    } else {
      for (CopilotRecommendationResponse r : recs.stream().limit(3).toList()) {
        lines.add(String.format(Locale.ROOT,
            "Rec #%d [%s] Status: %s | Category: %s | Model: %s",
            r.id(), r.riskLevel(), r.status(), r.recommendationCategory(), safeAscii(r.modelVersion())));
        lines.add("  Action: " + safeAscii(r.actionTitle()));
        lines.add("  Benefit (Estimate): " + safeAscii(r.merchantBenefitSummary()));
        if (r.decidedAt() != null) {
          lines.add("  Decision: " + r.status() + " at " + r.decidedAt().format(TS_FMT)
              + " by " + safeAscii(r.lastActionBy()));
        }
      }
    }

    lines.add("7. INTERVENTION HISTORY & 8. BASELINE VS POST-INTERVENTION COMPARISON");
    if (impacts.isEmpty()) {
      lines.add("No before/after impact measurement recorded yet.");
    } else {
      ImpactMeasurementResponse imp = impacts.get(0);
      lines.add("Comparability: " + (imp.comparability() != null ? imp.comparability().status() : "N/A")
          + " | Calculation v" + safeAscii(imp.calculationVersion())
          + " | Measured: " + (imp.measuredAt() != null ? imp.measuredAt().format(TS_FMT) : "N/A"));
      if (imp.intervention() != null) {
        lines.add("Intervention: " + safeAscii(imp.intervention().interventionStatus())
            + " | Post Batch: " + safeAscii(imp.intervention().postBatchId() != null ? imp.intervention().postBatchId() : "N/A"));
      }
      if (imp.metrics() != null) {
        for (ImpactMetricDelta d : imp.metrics()) {
          if (!d.available()) {
            lines.add("  " + safeAscii(d.label()) + ": N/A (" + safeAscii(d.explanation()) + ")");
          } else {
            String chg = d.percentagePointDiff() != null
                ? String.format(Locale.ROOT, "%+.2f pp", d.percentagePointDiff())
                : (d.pctDiff() != null ? String.format(Locale.ROOT, "%+.2f%%", d.pctDiff()) : "N/A");
            lines.add(String.format(Locale.ROOT, "  %s: %s -> %s (%s) [%s]",
                safeAscii(d.label()), d.baselineValue(), d.postValue(), chg, d.direction()));
          }
        }
      }

      lines.add("9. FORECAST VS ACTUAL");
      if (imp.forecastVsActual() != null && imp.forecastVsActual().comparable()) {
        var fva = imp.forecastVsActual();
        lines.add(String.format(Locale.ROOT,
            "Original Forecast: INR %s | Observed Post: INR %s | Error: INR %s | Model: %s",
            fva.originalForecastInr(), fva.observedPostResultInr(), fva.forecastErrorInr(), safeAscii(fva.modelVersion())));
      } else {
        lines.add("Forecast vs actual comparison unavailable or non-comparable.");
      }

      if (imp.interpretation() != null) {
        lines.add("Interpretation: " + safeAscii(imp.interpretation().overallHeadline()));
      }
    }

    lines.add("10. DATA QUALITY LIMITATIONS & 11. NON-CAUSAL DISCLAIMER");
    lines.add("Note: All ML models were trained on synthetic merchant cohorts (v2.1.0), not live Paytm production telemetry.");
    lines.add("Disclaimer: Before/after comparisons report observed changes only and do NOT prove causal impact or guarantee revenue recovery.");
    return lines;
  }

  private byte[] renderPdf(List<String> rawLines) {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
      PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
      PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

      List<String> wrapped = new ArrayList<>();
      for (String l : rawLines) {
        wrapped.addAll(wrapLine(safeAscii(l), 92));
      }

      int idx = 0;
      while (idx < wrapped.size()) {
        PDPage page = new PDPage(PDRectangle.A4);
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
          cs.beginText();
          cs.setLeading(13.5f);
          cs.newLineAtOffset(42f, 795f);
          int linesOnPage = 0;
          while (idx < wrapped.size() && linesOnPage < 54) {
            String line = wrapped.get(idx++);
            boolean isHeader = line.startsWith("PAYTM MERCHANT") || line.matches("^\\d+\\.\\s+.*");
            cs.setFont(isHeader ? bold : regular, isHeader ? 10.5f : 9.2f);
            cs.showText(line);
            cs.newLine();
            linesOnPage++;
          }
          cs.endText();
        }
      }
      doc.save(baos);
      return baos.toByteArray();
    } catch (IOException ex) {
      throw new IllegalStateException("Failed to render PDF report.", ex);
    }
  }

  private List<String> wrapLine(String text, int maxLen) {
    if (text.length() <= maxLen) return List.of(text);
    List<String> out = new ArrayList<>();
    int pos = 0;
    while (pos < text.length()) {
      int end = Math.min(text.length(), pos + maxLen);
      if (end < text.length()) {
        int space = text.lastIndexOf(' ', end);
        if (space > pos + 10) end = space;
      }
      out.add(text.substring(pos, end).trim());
      pos = end;
      while (pos < text.length() && text.charAt(pos) == ' ') pos++;
    }
    return out;
  }

  private String safeAscii(String input) {
    if (input == null) return "";
    return input.replace("₹", "INR ")
        .replace("→", "->")
        .replace("–", "-")
        .replace("—", "-")
        .replaceAll("[^\\x20-\\x7E]", " ")
        .replaceAll("\\s+", " ")
        .trim();
  }

  private boolean isConsumerOutgoing(Transaction t) {
    if (t.getPaymentChannel() == null) return false;
    String ch = t.getPaymentChannel().toUpperCase(Locale.ROOT);
    return ch.endsWith("_PAID") || ch.endsWith("_DEBIT");
  }
}
