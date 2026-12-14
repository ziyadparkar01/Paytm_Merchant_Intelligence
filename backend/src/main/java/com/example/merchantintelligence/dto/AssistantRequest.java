package com.example.merchantintelligence.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request payload for the AI Financial Assistant endpoint, supporting optional multi-turn memory.
 */
public record AssistantRequest(
    @NotBlank(message = "Question must not be blank.")
    @Size(max = 500, message = "Question must contain at most 500 characters.")
    String question,
    List<ChatTurn> history
) {

  public record ChatTurn(String role, String content) {
  }

  public AssistantRequest(String question) {
    this(question, List.of());
  }
}
