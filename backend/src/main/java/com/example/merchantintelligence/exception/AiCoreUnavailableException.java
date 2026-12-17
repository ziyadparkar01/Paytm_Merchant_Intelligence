package com.example.merchantintelligence.exception;

/**
 * Raised when the required AI Copilot LLM core is unconfigured or unavailable, ensuring the
 * product stops cleanly instead of faking intelligence without AI.
 */
public class AiCoreUnavailableException extends RuntimeException {

  public AiCoreUnavailableException(String message) {
    super(message);
  }
}
