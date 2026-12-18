package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.merchantintelligence.dto.ConsentRequest;
import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.repository.TransactionRepository;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class PanelDemoReportExportTest {
  @Autowired private MerchantUserRepository userRepository;
  @Autowired private TransactionRepository transactionRepository;
  @Autowired private ConsentService consentService;
  @Autowired private CsvImportService csvImportService;
  @Autowired private CopilotService copilotService;
  @Autowired private MerchantReportService reportService;

  @Test
  void exportsPanelDemoAnalysisPdf() throws Exception {
    String ownerSub = "panel-report-demo";
    String merchantId = "SYNTH_PANEL_REPORT";
    LocalDateTime now = LocalDateTime.now();
    MerchantUser user = new MerchantUser(ownerSub, "panel-demo@example.invalid", "Panel Demo",
        null, "Electronics Demo", "GOOGLE", now, now);
    user.switchActiveMerchant(merchantId, "Electronics Demo");
    userRepository.save(user);
    consentService.grantConsent(ownerSub, new ConsentRequest(true, true, true));

    byte[] csv = Files.readAllBytes(Path.of("../demo-data/merchants/panel_demo_electronics.csv"));
    var parsed = csvImportService.parseCsvDetailed(merchantId, new ByteArrayInputStream(csv));
    assertThat(parsed.rejectedCount()).isZero();
    transactionRepository.saveAll(parsed.transactions());
    var recommendation = copilotService.analyzeAndRecommend(ownerSub);
    assertThat(recommendation).isNotNull();

    byte[] pdf = reportService.exportPdfReport(ownerSub);
    assertThat(pdf.length).isGreaterThan(1000);
    assertThat(new String(pdf, 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");

    String destination = System.getProperty("panel.demo.report.path");
    if (destination != null && !destination.isBlank()) {
      Path output = Path.of(destination).toAbsolutePath();
      Files.createDirectories(output.getParent());
      Files.write(output, pdf);
    }
  }
}
