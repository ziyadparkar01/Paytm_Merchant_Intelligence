package com.example.merchantintelligence.dto;

import java.util.List;

/**
 * Response payload returned by the AI Financial Assistant endpoints,
 * carrying formatted insights, verified facts, highlighted terms, and optional structured table rows.
 */
public record AssistantResponse(
    String answer,
    String mode,
    String disclaimer,
    List<String> verifiedFacts,
    AssistantTable table,
    List<String> highlights,
    List<String> suggestedQuestions
) {

  public record AssistantTable(
      String title,
      List<String> columns,
      List<List<String>> rows
  ) {
  }

  public AssistantResponse(String answer, String mode, String disclaimer) {
    this(answer, mode, disclaimer, List.of(), null, List.of(), List.of());
  }

  public AssistantResponse(
      String answer,
      String mode,
      String disclaimer,
      List<String> verifiedFacts) {
    this(answer, mode, disclaimer, verifiedFacts, null, List.of(), List.of());
  }
}
