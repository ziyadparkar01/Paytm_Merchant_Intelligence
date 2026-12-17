package com.example.merchantintelligence.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.merchantintelligence.model.MerchantUser;
import com.example.merchantintelligence.model.Transaction;
import com.example.merchantintelligence.repository.MerchantUserRepository;
import com.example.merchantintelligence.security.JwtSessionService;
import com.example.merchantintelligence.security.SecretCryptoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GatewayAndCsvTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private MerchantUserRepository userRepository;

  @Autowired
  private JwtSessionService jwtSessionService;

  private String authHeader;

  @BeforeEach
  void setUp() {
    LocalDateTime now = LocalDateTime.now();
    MerchantUser user = userRepository.findByGoogleSub("TEST-GATEWAY-SUB")
        .orElseGet(() -> userRepository.save(new MerchantUser(
            "TEST-GATEWAY-SUB",
            "gateway@test.local",
            "Gateway Merchant",
            null,
            "Metro Stores",
            "GOOGLE",
            now,
            now
        )));
    authHeader = "Bearer " + jwtSessionService.issueToken(user);
  }

  @Test
  void secretCryptoEncryptsAndDecryptsAtRest() {
    SecretCryptoService crypto = new SecretCryptoService("test-encryption-secret-32-chars!!");
    String encrypted = crypto.encrypt("rzp_secret_123456");

    assertThat(encrypted).isNotBlank().doesNotContain("rzp_secret_123456");
    assertThat(crypto.decrypt(encrypted)).isEqualTo("rzp_secret_123456");
  }

  @Test
  void razorpayClientParsesPaymentsAndConvertsPaiseToRupees() throws Exception {
    RazorpayGatewayClient client = new RazorpayGatewayClient(new ObjectMapper());
    String samplePayload = """
        {
          "entity": "collection",
          "items": [
            {
              "id": "pay_Test001",
              "amount": 125050,
              "fee": 236,
              "status": "captured",
              "method": "upi",
              "vpa": "customer@okicici",
              "created_at": 1765600000
            },
            {
              "id": "pay_Test002",
              "amount": 49900,
              "fee": null,
              "status": "failed",
              "method": "card",
              "email": "buyer@example.com",
              "error_reason": "issuer_declined",
              "created_at": 1765601000
            }
          ]
        }
        """;

    List<Transaction> parsed = client.parsePaymentsResponse("rzp_test_demo", samplePayload);
    assertThat(parsed).hasSize(2);
    assertThat(parsed.get(0).getReferenceId()).isEqualTo("pay_Test001");
    assertThat(parsed.get(0).getAmount()).isEqualByComparingTo("1250.50");
    assertThat(parsed.get(0).getFeeAmount()).isEqualByComparingTo("2.36");
    assertThat(parsed.get(0).getStatus()).isEqualTo("SUCCESS");
    assertThat(parsed.get(1).getStatus()).isEqualTo("FAILED");
    assertThat(parsed.get(1).getFailureReason()).isEqualTo("ISSUER_DECLINED");
  }

  @Test
  void csvParserValidatesAndMapsTransactionRows() throws Exception {
    CsvImportService parser = new CsvImportService(null, null, null);
    String csv = """
        reference_id,customer_label,payment_method,payment_channel,amount,status,failure_reason,settlement_status,transaction_time
        CSV-101,Aarav@okaxis,UPI,GPAY_UPI,450.00,SUCCESS,,PENDING_SETTLEMENT,2026-12-13T10:00:00
        CSV-102,Neha Card,CARD,CREDIT_CARD,1999.00,FAILED,BANK_TIMEOUT,NOT_APPLICABLE,2026-12-13T11:00:00
        """;

    List<Transaction> rows = parser.parseStream(
        "MERCH-CSV", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));

    assertThat(rows).hasSize(2);
    assertThat(rows.get(0).getMerchantId()).isEqualTo("MERCH-CSV");
    assertThat(rows.get(0).getPaymentChannel()).isEqualTo("GPAY_UPI");
    assertThat(rows.get(1).getFailureReason()).isEqualTo("BANK_TIMEOUT");
  }

  @Test
  void csvParserSupportsPaytmGpayAndBankStatementAliases() throws Exception {
    CsvImportService parser = new CsvImportService(null, null, null);
    String exportCsv = """
        "Transaction ID","Date","Particulars","Amount (INR)","Mode","Status"
        "UTR998877","14/12/2026","rahul@okaxis","₹1,250.50","UPI","Completed"
        "UTR998878","14-12-2026","Neha Card","Rs. 500","Card","Declined"
        """;

    List<Transaction> rows = parser.parseStream(
        "USER_DEMO", new ByteArrayInputStream(exportCsv.getBytes(StandardCharsets.UTF_8)));

    assertThat(rows).hasSize(2);
    assertThat(rows.get(0).getReferenceId()).isEqualTo("UTR998877");
    assertThat(rows.get(0).getPaymentChannel()).isEqualTo("GPAY_UPI");
    assertThat(rows.get(0).getStatus()).isEqualTo("SUCCESS");
    assertThat(rows.get(1).getPaymentMethod()).isEqualTo("CARD");
    assertThat(rows.get(1).getStatus()).isEqualTo("FAILED");
  }

  @Test
  void connectsPaytmSandboxGatewaySimulatesLivePaymentAndImportsCsv() throws Exception {
    // 1. Connect Paytm Sandbox gateway by Merchant ID
    mockMvc.perform(post("/api/gateways/connect")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"provider":"PAYTM_SANDBOX","merchantId":"PAYTM_PITCH_01","displayName":"Pitch Store"}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.merchantId").value("PAYTM_PITCH_01"))
        .andExpect(jsonPath("$.fetchedCount").value(35))
        .andExpect(jsonPath("$.insertedCount").value(35));

    // 2. Dashboard now reflects the connected merchant's 35 transactions
    mockMvc.perform(get("/api/dashboard").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalTransactions").value(35));

    // 3. Simulate a live incoming payment
    mockMvc.perform(post("/api/payments/simulate").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.referenceId").isNotEmpty());

    // 4. CSV upload is blocked with 403 until DPDP consent is granted, then succeeds
    String csvBody = """
        reference_id,customer_label,payment_method,payment_channel,amount,status,failure_reason,settlement_status,transaction_time
        CSV-LIVE-01,Ananya@oksbi,UPI,GPAY_UPI,920.00,SUCCESS,,PENDING_SETTLEMENT,2026-12-14T09:15:00
        """;
    MockMultipartFile file = new MockMultipartFile(
        "file", "statement.csv", "text/csv", csvBody.getBytes(StandardCharsets.UTF_8));

    mockMvc.perform(multipart("/api/transactions/import")
            .file(file)
            .header("Authorization", authHeader))
        .andExpect(status().isForbidden());

    mockMvc.perform(post("/api/consent")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(true));

    mockMvc.perform(multipart("/api/transactions/import")
            .file(file)
            .header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.insertedCount").value(1))
        .andExpect(jsonPath("$.message", containsString("Imported 1 transactions from CSV")));

    // 5. External webhook rejects missing secret when WEBHOOK_SECRET is blank
    mockMvc.perform(post("/api/webhooks/payments")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"customerLabel":"Webhook User","paymentMethod":"UPI","amount":150,"status":"SUCCESS"}
                """))
        .andExpect(status().isForbidden());

    // 6. Switch back to DEMO_STORE cleanly
    mockMvc.perform(post("/api/gateways/switch")
            .header("Authorization", authHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"merchantId\":\"DEMO_STORE\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.activeMerchantId").value("DEMO_STORE"));

    mockMvc.perform(get("/api/gateways").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(greaterThan(0)));

    mockMvc.perform(get("/api/gateways/env-status").header("Authorization", authHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.admin").value(true))
        .andExpect(jsonPath("$.configured").value(true))
        .andExpect(jsonPath("$.keyId").value("rzp_te••••demo"));

    // 7. A second Google user cannot view/connect server env keys, Razorpay portal, or hijack another user's merchantId
    LocalDateTime now = LocalDateTime.now();
    MerchantUser otherUser = userRepository.findByGoogleSub("OTHER-USER-SUB")
        .orElseGet(() -> userRepository.save(new MerchantUser(
            "OTHER-USER-SUB",
            "other@test.local",
            "Other Merchant",
            null,
            "Other Store",
            "GOOGLE",
            now,
            now
        )));
    otherUser.switchActiveMerchant("USER_other123", "Other Store");
    userRepository.save(otherUser);
    String otherAuthHeader = "Bearer " + jwtSessionService.issueToken(otherUser);

    mockMvc.perform(get("/api/gateways/env-status").header("Authorization", otherAuthHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.admin").value(false))
        .andExpect(jsonPath("$.configured").value(false))
        .andExpect(jsonPath("$.keyId").value(""));

    mockMvc.perform(post("/api/gateways/connect-env").header("Authorization", otherAuthHeader))
        .andExpect(status().isForbidden());

    mockMvc.perform(post("/api/gateways/connect")
            .header("Authorization", otherAuthHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"provider":"RAZORPAY","merchantId":"rzp_test_other","apiSecret":"some_secret"}
                """))
        .andExpect(status().isForbidden());

    mockMvc.perform(post("/api/gateways/connect")
            .header("Authorization", otherAuthHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"provider":"PAYTM_SANDBOX","merchantId":"PAYTM_PITCH_01","displayName":"Hijack Attempt"}
                """))
        .andExpect(status().isForbidden());

    // 8. Second user grants DPDP consent, then uploads CSV & PDF cleanly into their isolated workspace
    mockMvc.perform(post("/api/consent")
            .header("Authorization", otherAuthHeader)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(true));

    MockMultipartFile otherCsv = new MockMultipartFile(
        "file", "other.csv", "text/csv", csvBody.getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import")
            .file(otherCsv)
            .header("Authorization", otherAuthHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.merchantId").value("USER_other123"))
        .andExpect(jsonPath("$.insertedCount").value(1));

    // 9. Second user uploads a Google Pay style PDF statement directly into their private workspace
    byte[] pdfBytes = createSampleGpayPdfBytes();
    MockMultipartFile pdfFile = new MockMultipartFile(
        "file", "gpay_statement.pdf", "application/pdf", pdfBytes);
    mockMvc.perform(multipart("/api/transactions/import")
            .file(pdfFile)
            .header("Authorization", otherAuthHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.provider").value("PDF_IMPORT"))
        .andExpect(jsonPath("$.fetchedCount").value(2))
        .andExpect(jsonPath("$.insertedCount").value(2));

    // 10. Copilot succeeds cleanly using the local Tribuo ML engine without LLM_API_KEY, and DELETE /api/consent erases workspace data
    mockMvc.perform(post("/api/copilot/analyze").header("Authorization", otherAuthHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.modelUsed").value(org.hamcrest.Matchers.containsString("PaytmMerchantGrowthCopilot-TribuoEnsemble")))
        .andExpect(jsonPath("$.observedFacts").isArray());

    mockMvc.perform(delete("/api/consent").header("Authorization", otherAuthHeader))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revoked").value(true))
        .andExpect(jsonPath("$.deletedTransactions").value(3))
        .andExpect(jsonPath("$.deletedRecommendations").value(1));
  }

  private byte[] createSampleGpayPdfBytes() throws Exception {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      PDPage page = new PDPage();
      doc.addPage(page);
      PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
      try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
        cs.beginText();
        cs.setFont(font, 11);
        cs.setLeading(16f);
        cs.newLineAtOffset(40, 720);
        cs.showText("Google Pay Transaction statement");
        cs.newLine();
        cs.showText("28 Aug, 2026 Received from Shazia Parkar Rs. 20");
        cs.newLine();
        cs.showText("12:20 PM UPI Transaction ID: 128631577605");
        cs.newLine();
        cs.showText("31 Aug, 2026 Paid to Mr Sambhav Bohra Rs. 50");
        cs.newLine();
        cs.showText("10:49 PM UPI Transaction ID: 624318341770");
        cs.endText();
      }
      doc.save(out);
      return out.toByteArray();
    }
  }
}
