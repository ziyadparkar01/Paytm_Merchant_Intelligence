package com.example.merchantintelligence.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request payload for the AI Financial Assistant endpoint, supporting optional multi-turn memory
 * and an optional response language (en, hi, hinglish, or kn). All answers remain grounded in
 * backend facts regardless of the selected language.
 */
public record AssistantRequest(
    @NotBlank(message = "Question must not be blank.")
    @Size(max = 500, message = "Question must contain at most 500 characters.")
    String question,
    List<ChatTurn> history,
    String lang
) {

  public record ChatTurn(String role, String content) {
  }

  public AssistantRequest(String question) {
    this(question, List.of(), "en");
  }

  public AssistantRequest(String question, List<ChatTurn> history) {
    this(question, history, "en");
  }
}
