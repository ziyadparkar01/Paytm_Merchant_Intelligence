package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.example.merchantintelligence.dto.SmartAnalyticsResponse;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class AnalyticsServiceTest {

  @Mock
  private TransactionRepository repository;

  @InjectMocks
  private AnalyticsService analyticsService;

  @Test
  void computesPeriodComparisonChannelReliabilityAndFeeSavings() {
    LocalDate today = LocalDate.now();
    LocalDateTime currentWindow = today.minusDays(1).atTime(19, 15);
    LocalDateTime prevWindow = today.minusDays(9).atTime(19, 15);

    List<Transaction> records = List.of(
        new Transaction(
            "PMI-1", "Aarav Traders", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("2000.00"), BigDecimal.ZERO, new BigDecimal("2000.00"),
            "SUCCESS", null, "SETTLED", "SET-1", currentWindow, currentWindow.plusDays(1)
        ),
        new Transaction(
            "PMI-2", "Neha Boutique", "CARD", "CREDIT_CARD",
            new BigDecimal("3000.00"), new BigDecimal("55.50"), new BigDecimal("2944.50"),
            "SUCCESS", null, "SETTLED", "SET-1", currentWindow.minusHours(1), currentWindow.plusDays(1)
        ),
        new Transaction(
            "PMI-3", "Rohan Electronics", "CARD", "CREDIT_CARD",
            new BigDecimal("1500.00"), BigDecimal.ZERO, BigDecimal.ZERO,
            "FAILED", "ISSUER_DECLINED", "NOT_APPLICABLE", null, currentWindow.minusHours(2), null
        ),
        new Transaction(
            "PMI-4", "Priya Mart", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("1000.00"),
            "SUCCESS", null, "SETTLED", "SET-0", prevWindow, prevWindow.plusDays(1)
        )
    );

    when(repository.findByMerchantIdOrderByTransactionTimeDesc(Transaction.DEFAULT_DEMO_MERCHANT_ID))
        .thenReturn(records);

    SmartAnalyticsResponse smart = analyticsService.getSmartAnalytics();

    assertThat(smart.weeklyComparison().currentVolume()).isEqualByComparingTo("5000.00");
    assertThat(smart.weeklyComparison().previousVolume()).isEqualByComparingTo("1000.00");
    assertThat(smart.weeklyComparison().volumeChangePct()).isEqualTo(400.0);

    assertThat(smart.topFailureReasons()).hasSize(1);
    assertThat(smart.topFailureReasons().get(0).reason()).isEqualTo("ISSUER_DECLINED");

    assertThat(smart.paymentMixEconomics().totalFeesPaid()).isEqualByComparingTo("55.50");
    assertThat(smart.paymentMixEconomics().estimatedMonthlyFeeSavingsIfShift()).isPositive();

    assertThat(smart.peakActivity().peakHourWindow()).isEqualTo("19:00–20:00");
    assertThat(smart.recommendations()).isNotEmpty();
    assertThat(smart.businessSummary()).contains("5000");
  }

  @Test
  void anchorsHistoricalLedgerToLatestTransactionDateWhenRecentWindowIsEmpty() {
    LocalDate latestDate = LocalDate.now().minusDays(90);
    LocalDateTime latestTx = latestDate.atTime(14, 30);
    LocalDateTime priorWeekTx = latestDate.minusDays(8).atTime(11, 15);

    List<Transaction> records = List.of(
        new Transaction(
            "HIST-1", "Aarav Traders", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("2500.00"), BigDecimal.ZERO, new BigDecimal("2500.00"),
            "SUCCESS", null, "SETTLED", "SET-10", latestTx, latestTx.plusDays(1)
        ),
        new Transaction(
            "HIST-2", "Neha Boutique", "CARD", "CREDIT_CARD",
            new BigDecimal("1500.00"), new BigDecimal("27.00"), new BigDecimal("1473.00"),
            "SUCCESS", null, "SETTLED", "SET-11", latestTx.minusDays(2), latestTx.minusDays(1)
        ),
        new Transaction(
            "HIST-3", "Priya Mart", "UPI", "PAYTM_UPI_QR",
            new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("1000.00"),
            "SUCCESS", null, "SETTLED", "SET-09", priorWeekTx, priorWeekTx.plusDays(1)
        )
    );

    when(repository.findByMerchantIdOrderByTransactionTimeDesc(Transaction.DEFAULT_DEMO_MERCHANT_ID))
        .thenReturn(records);

    SmartAnalyticsResponse smart = analyticsService.getSmartAnalytics();

    assertThat(smart.weeklyComparison().label()).isEqualTo("Last 7 Days vs Previous 7 Days");
    assertThat(smart.weeklyComparison().currentVolume()).isEqualByComparingTo("4000.00");
    assertThat(smart.weeklyComparison().previousVolume()).isEqualByComparingTo("1000.00");
    assertThat(smart.weeklyComparison().volumeChangePct()).isEqualTo(300.0);

    assertThat(smart.monthlyComparison().label()).isEqualTo("Last 30 Days vs Previous 30 Days");
    assertThat(smart.monthlyComparison().currentVolume()).isEqualByComparingTo("5000.00");

    assertThat(smart.businessSummary()).contains("(anchored to latest ledger date " + latestDate + ")");
  }
}
