package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.AssistantRequest.ChatTurn;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Calls an OpenAI-compatible Chat Completions endpoint (auto-routing Google Gemini {@code AIza...}
 * keys and Groq {@code gsk_...} keys cleanly alongside OpenAI) with multi-turn memory.
 */
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {

  private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmClient.class);
  private static final String DEFAULT_OPENAI_URL = "https://api.openai.com/v1/chat/completions";
  private static final String GEMINI_OPENAI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
  private static final String GROQ_OPENAI_URL = "https://api.groq.com/openai/v1/chat/completions";

  private final String apiUrl;
  private final String apiKey;
  private final String model;
  private final ObjectMapper objectMapper;
  private final HttpClient httpClient;
  private final boolean privacyDesignAuthorized;

  public OpenAiCompatibleLlmClient(
      String apiUrl,
      String apiKey,
      String model,
      ObjectMapper objectMapper) {
    this(apiUrl, apiKey, model, objectMapper, false);
  }

  @Autowired
  public OpenAiCompatibleLlmClient(
      @Value("${app.llm.api-url:" + DEFAULT_OPENAI_URL + "}") String apiUrl,
      @Value("${app.llm.api-key:}") String apiKey,
      @Value("${app.llm.model:gpt-4o-mini}") String model,
      ObjectMapper objectMapper,
      @Value("${app.llm.privacy-design-authorized:false}") boolean privacyDesignAuthorized) {
    this.apiKey = apiKey == null ? "" : apiKey.trim();
    this.apiUrl = resolveEndpointUrl(apiUrl, this.apiKey);
    this.model = resolveModelName(model, this.apiKey, this.apiUrl);
    this.objectMapper = objectMapper;
    this.privacyDesignAuthorized = privacyDesignAuthorized;
    this.httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8))
        .build();
  }

  @Override
  public boolean isConfigured() {
    return privacyDesignAuthorized && !apiKey.isBlank() && !apiUrl.isBlank();
  }

  @Override
  public String modelIdentifier() {
    return model;
  }

  @Override
  public Optional<String> generateGroundedAnswer(String systemPrompt, String userPrompt) {
    return generateGroundedAnswer(systemPrompt, List.of(), userPrompt);
  }

  @Override
  public Optional<String> generateGroundedAnswer(
      String systemPrompt, List<ChatTurn> history, String userPrompt) {
    if (!isConfigured()) {
      return Optional.empty();
    }

    try {
      List<Map<String, String>> messages = new ArrayList<>();
      messages.add(Map.of("role", "system", "content", systemPrompt));
      if (history != null) {
        int start = Math.max(0, history.size() - 6);
        for (int i = start; i < history.size(); i++) {
          ChatTurn turn = history.get(i);
          if (turn == null || turn.content() == null || turn.content().isBlank()) {
            continue;
          }
          String role = "assistant".equalsIgnoreCase(turn.role()) ? "assistant" : "user";
          String content = turn.content().length() > 600
              ? turn.content().substring(0, 600)
              : turn.content();
          messages.add(Map.of("role", role, "content", content));
        }
      }
      messages.add(Map.of("role", "user", "content", userPrompt));

      Map<String, Object> payload = Map.of(
          "model", model,
          "temperature", 0.15,
          "max_tokens", 1500,
          "messages", messages
      );

      String jsonBody = objectMapper.writeValueAsString(payload);
      HttpRequest request = HttpRequest.newBuilder()
          .uri(URI.create(apiUrl))
          .timeout(Duration.ofSeconds(20))
          .header("Content-Type", "application/json")
          .header("Authorization", "Bearer " + apiKey)
          .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
          .build();

      HttpResponse<String> response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString());

      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        log.warn("LLM provider returned non-2xx status: {}", response.statusCode());
        return Optional.empty();
      }

      JsonNode root = objectMapper.readTree(response.body());
      String content = root.path("choices").path(0).path("message").path("content").asText("");
      return content.isBlank() ? Optional.empty() : Optional.of(content.trim());
    } catch (Exception ex) {
      log.warn("LLM call failed, falling back to local financial brain: {}", ex.getMessage());
      return Optional.empty();
    }
  }

  private boolean isGoogleGeminiKey(String key) {
    return key.startsWith("AIza") || key.startsWith("AQ.");
  }

  private String resolveEndpointUrl(String configuredUrl, String key) {
    String raw = configuredUrl == null ? "" : configuredUrl.trim();
    if (!raw.isBlank() && !DEFAULT_OPENAI_URL.equalsIgnoreCase(raw)) {
      return raw;
    }
    if (isGoogleGeminiKey(key)) {
      return GEMINI_OPENAI_URL;
    }
    if (key.startsWith("gsk_")) {
      return GROQ_OPENAI_URL;
    }
    return raw.isBlank() ? DEFAULT_OPENAI_URL : raw;
  }

  private String resolveModelName(String configuredModel, String key, String resolvedUrl) {
    String raw = configuredModel == null ? "" : configuredModel.trim();
    if (!raw.isBlank() && !"gpt-4o-mini".equalsIgnoreCase(raw)) {
      return raw;
    }
    if (isGoogleGeminiKey(key) || resolvedUrl.contains("generativelanguage.googleapis.com")) {
      return "gemini-3.5-flash-lite";
    }
    if (key.startsWith("gsk_") || resolvedUrl.contains("api.groq.com")) {
      return "llama-3.3-70b-versatile";
    }
    return raw.isBlank() ? "gpt-4o-mini" : raw;
  }
}
