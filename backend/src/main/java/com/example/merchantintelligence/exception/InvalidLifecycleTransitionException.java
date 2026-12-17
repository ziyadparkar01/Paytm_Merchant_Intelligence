package com.example.merchantintelligence.exception;

/**
 * Raised when a requested recommendation lifecycle status change is not permitted.
 */
public class InvalidLifecycleTransitionException extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  public InvalidLifecycleTransitionException(Long id, String fromStatus, String toStatus) {
    super("Invalid lifecycle transition for recommendation " + id + ": " + fromStatus + " -> " + toStatus);
  }
}
