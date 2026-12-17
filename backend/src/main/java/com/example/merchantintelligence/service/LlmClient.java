package com.example.merchantintelligence.service;

import com.example.merchantintelligence.dto.AssistantRequest.ChatTurn;
import java.util.List;
import java.util.Optional;

/**
 * Abstraction for calling a neural LLM provider (Gemini, Groq, or OpenAI-compatible)
 * with backend-grounded financial context and conversation memory.
 */
public interface LlmClient {

  boolean isConfigured();

  default String modelIdentifier() {
    return "llm";
  }

  Optional<String> generateGroundedAnswer(String systemPrompt, String userPrompt);

  default Optional<String> generateGroundedAnswer(
      String systemPrompt, List<ChatTurn> history, String userPrompt) {
    return generateGroundedAnswer(systemPrompt, userPrompt);
  }
}
