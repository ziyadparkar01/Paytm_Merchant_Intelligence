package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.mockito.MockMakers.SUBCLASS;

import com.example.merchantintelligence.ml.MerchantFeatureExtractor;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class StatementQualityTest {
  private final TransactionRepository repo = mock(TransactionRepository.class);
  private final MerchantAlertService alerts = new MerchantAlertService(repo, null, null, new MerchantFeatureExtractor());

  private List<Transaction> parse(String csv) throws IOException {
    return new CsvImportService(null, null, null).parseStream("M",
        new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
  }

  private WeeklyIntelligenceService.WeeklySummaryResponse weekly(List<Transaction> rows) {
    return new WeeklyIntelligenceService(repo, null, null, alerts, null)
        .buildSummary(new MerchantUser(), "M", false, rows, List.of(), alerts.evaluateLedger("M", rows));
  }

  @Test
  void bankPdfKeepsDirectionsWithoutClaimingGatewaySuccessOrSettlement() {
    var rows = new PdfStatementParser().parseExtractedText("M", """
        2026-01-01 Transfer 200.00 CR
        2026-01-01 Credit card payment 25.00 DR
        28 Aug, 2026 Received from A Rs. 20
        31 Aug, 2026 Paid to B Rs. 50
        """);
    assertThat(rows).extracting(PaymentMixAnalyticsService::isConsumerOutgoing)
        .containsExactly(false, true, false, true);
    assertThat(rows).allSatisfy(t -> {
      assertThat(t.getStatus()).isEqualTo("UNKNOWN");
      assertThat(t.getSettlementStatus()).isEqualTo("UNKNOWN");
      assertThat(t.getSettlementBatchId()).isNull();
      assertThat(t.getSettledAt()).isNull();
      assertThat(t.getSettledAmount()).isNull();
      assertThat(t.getFeeAmount()).isNull();
    });
    when(repo.findByMerchantIdOrderByTransactionTimeDesc("M")).thenReturn(rows);
    var smart = new AnalyticsService(repo).getSmartAnalytics("M");
    assertThat(smart.businessSummary()).contains("rates are unavailable", "2 receipts");
    assertThat(smart.channelReliability()).isEmpty();
  }

  @Test
  void sparseCsvWarnsWithoutRejectingRowsOrInventingFailures() throws IOException {
    String input = "credit,debit\n10,\n,11\n12,\n13,\n14,\n15,\n";
    var users = mock(MerchantUserRepository.class);
    when(users.findByGoogleSub("owner")).thenReturn(Optional.of(new MerchantUser()));
    var importer = new CsvImportService(users,
        mock(GatewayService.class, withSettings().mockMaker(SUBCLASS)),
        mock(LivePaymentStreamService.class, withSettings().mockMaker(SUBCLASS)));
    var result = importer.importCsv("owner", new MockMultipartFile(
        "file", "statement.csv", "text/csv", input.getBytes(StandardCharsets.UTF_8)));
    assertThat(result.message()).contains("Limited data", "statuses", "upload time", "methods");
    assertThat(result.rowErrors()).isEmpty();
    assertThat(result.rejectedCount()).isZero();
    var receipts = parse(input).stream().filter(t -> !PaymentMixAnalyticsService.isConsumerOutgoing(t)).toList();
    assertThat(receipts).hasSize(5);
    var review = weekly(receipts);
    assertThat(review.acceptance().successfulCount()).isZero();
    assertThat(review.acceptance().failedCount()).isZero();
    assertThat(review.paymentMix().nonUpiSharePct()).isZero();
    assertThat(review.failuresAndSettlements().settlementDataObserved()).isFalse();
    assertThat(review.failuresAndSettlements().summaryNote()).contains("rates unavailable");
    assertThat(review.failuresAndSettlements().alerts().get(0).alertKey()).startsWith("INSUFFICIENT_BATCH");
    assertThat(review.recommendedNextAction().category()).isEqualTo("DATA_READINESS");
  }

  @Test
  void preservesExplicitPayoutFieldsAndOnlyMeasuresSuppliedTimes() throws IOException {
    var rows = parse("""
        amount,status,transaction_time,settlement_status,settlement_batch_id,settled_at,fee_amount,settled_amount
        100,SUCCESS,2026-01-01T10:00:00,,,,,
        200,SUCCESS,2026-01-01T11:00:00,SETTLED,,,2,
        300,SUCCESS,2026-01-02T11:00:00,SETTLED,B-1,2026-01-02T13:30:00,3,297
        400,SUCCESS,2026-01-03T12:00:00,PENDING_SETTLEMENT,,,4,
        500,SUCCESS,2026-01-08T11:00:00,DISCREPANCY,,bad,5,
        """);
    assertThat(rows.get(0).getSettlementStatus()).isEqualTo("UNKNOWN");
    assertThat(rows.get(0).getFeeAmount()).isNull();
    assertThat(rows.get(1).getSettlementBatchId()).isNull();
    assertThat(rows.get(1).getSettledAmount()).isNull();
    assertThat(rows.get(1).getSettledAt()).isNull();
    assertThat(rows.get(2).getSettledAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 13, 30));
    when(repo.findByMerchantIdAndStatusIgnoreCaseOrderByTransactionTimeDesc("M", "SUCCESS")).thenReturn(rows);
    var report = new ReconciliationService(repo).getReconciliationReport("M");
    assertThat(report.batches()).singleElement().satisfies(b -> assertThat(b.batchId()).isEqualTo("B-1"));
    assertThat(report.summary().actualSettledAmount()).isEqualByComparingTo("297");
    assertThat(report.summary().totalDiscrepancyGap()).isZero();
    assertThat(report.summary().pendingSettlementAmount()).isEqualByComparingTo("396");
    var summary = weekly(rows).failuresAndSettlements();
    assertThat(summary.avgSettlementDelayHours()).isEqualTo(2.5);
    assertThat(summary.pendingSettlementInr()).isEqualByComparingTo("396");
    assertThat(summary.alerts()).noneMatch(a -> "SETTLEMENT_DELAY".equals(a.alertKey()));
  }

  @Test
  void pendingBacklogDoesNotSupplyAnAverageDelayOrImplyAFailure() throws IOException {
    var rows = parse("""
        amount,status,transaction_time,settlement_status
        6000,SUCCESS,2026-01-01T10:00:00,PENDING_SETTLEMENT
        100,SUCCESS,2026-01-02T10:00:00,
        100,PENDING,2026-01-08T10:00:00,
        100,PENDING,2026-01-09T10:00:00,
        100,PENDING,2026-01-10T10:00:00,
        """);
    var summary = weekly(rows).failuresAndSettlements();
    assertThat(summary.avgSettlementDelayHours()).isNull();
    assertThat(summary.pendingSettlementInr()).isEqualByComparingTo("6000");
    assertThat(summary.alerts()).singleElement().satisfies(a -> {
      assertThat(a.alertKey()).isEqualTo("SETTLEMENT_DELAY");
      assertThat(a.severity()).isEqualTo("MEDIUM");
      assertThat(a.evidenceSummary()).contains("timing unavailable");
    });
  }

  @Test
  void legacyShareUsesIdentifiedSuccessfulReceiptValueAndWithholdsBelowCoverageThreshold() throws IOException {
    var rows = parse("""
        amount,status,payment_channel,payment_provider
        100,SUCCESS,OTHER_UPI,PAYTM
        200,SUCCESS,PAYTM_UPI,GPAY
        700,SUCCESS,PAYTM_UPI,
        900,FAILED,PAYTM_UPI,PAYTM
        900,SUCCESS,PDF_SENT,PAYTM
        """);
    when(repo.findByMerchantIdOrderByTransactionTimeDesc("M")).thenReturn(rows, rows.subList(1, 5));
    var analytics = new AnalyticsService(repo);
    var smart = analytics.getSmartAnalytics("M");
    assertThat(smart.paymentMixEconomics().paytmChannelSharePct()).isEqualTo(33.33);
    assertThat(smart.businessSummary()).contains("33.33%").doesNotContain("Paytm channels");
    assertThat(smart.weeklyComparison().currentVolume()).isEqualByComparingTo("1000");
    var limited = analytics.getSmartAnalytics("M");
    assertThat(limited.businessSummary()).contains("withheld");
    assertThat(limited.paymentMixEconomics().paytmChannelSharePct()).isNull();
  }

  @Test
  void comparesProviderShareAndActualVolumeOverTheSameTimeWindowsAsAcceptance() throws IOException {
    var rows = parse("""
        amount,status,payment_provider,transaction_time
        50,SUCCESS,PAYTM,2026-01-01T10:00:00
        50,SUCCESS,PAYTM,2026-01-02T10:00:00
        100,SUCCESS,GPAY,2026-01-07T10:00:00
        100,SUCCESS,GPAY,2026-01-08T10:00:00
        100,SUCCESS,GPAY,2026-01-09T10:00:00
        100,SUCCESS,GPAY,2026-01-10T10:00:00
        """);
    var comparison = weekly(rows).periodComparison();
    assertThat(comparison.priorTxCount()).isEqualTo(2);
    assertThat(comparison.recentTxCount()).isEqualTo(4);
    assertThat(comparison.volumeChangePct()).isEqualTo(300.0);
    assertThat(comparison.paytmShareDeltaPp()).isEqualTo(-100.0);
    assertThat(alerts.evaluateLedger("M", rows)).singleElement().satisfies(a ->
        assertThat(a.evidenceSummary()).contains("timing unavailable").doesNotContain("24.0h"));
  }
}
