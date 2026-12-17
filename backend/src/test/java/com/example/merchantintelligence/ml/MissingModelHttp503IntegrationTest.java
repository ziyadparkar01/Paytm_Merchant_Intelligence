package com.example.merchantintelligence.ml;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
    "app.ml.model-path=classpath:ml/intentionally-missing-model.bin"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MissingModelHttp503IntegrationTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @Test
  void returnsHttp503WithoutFallbackWhenModelArtifactIsMissing() throws Exception {
    MvcResult login = mockMvc.perform(post("/api/auth/demo"))
        .andExpect(status().isOk())
        .andReturn();
    String token = objectMapper.readTree(login.getResponse().getContentAsString())
        .get("token").asText();
    String auth = "Bearer " + token;

    mockMvc.perform(post("/api/consent")
            .header("Authorization", auth)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"transactionAnalysisAllowed":true,"anonymizedAiProcessingAllowed":true,"actionRecommendationsAllowed":true}
                """))
        .andExpect(status().isOk());

    MockMultipartFile csv = new MockMultipartFile(
        "file",
        "valid.csv",
        "text/csv",
        """
        reference_id,customer_label,payment_method,payment_channel,amount,status,transaction_time
        M503-1,Buyer-1,UPI,PAYTM_UPI_QR,3200.00,SUCCESS,2026-12-10T10:00:00
        """.getBytes(StandardCharsets.UTF_8));
    mockMvc.perform(multipart("/api/transactions/import").file(csv).header("Authorization", auth))
        .andExpect(status().isOk());

    mockMvc.perform(get("/api/copilot/status").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.aiCoreConfigured").value(false))
        .andExpect(jsonPath("$.modelStatus").value("MISSING"));

    mockMvc.perform(post("/api/copilot/analyze").header("Authorization", auth))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("MISSING")));

    mockMvc.perform(get("/api/copilot/model-info").header("Authorization", auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ready").value(false))
        .andExpect(jsonPath("$.status").value("MISSING"));
  }
}
