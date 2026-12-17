package com.example.merchantintelligence.ml;

/**
 * Operational reliability gate preventing forced or misleading ML recommendations
 * on sparse, corrupted, borderline, or out-of-distribution merchant profiles.
 */
public enum PredictionReliability {
  VALID,
  LOW_CONFIDENCE,
  INSUFFICIENT_DATA,
  UNSUPPORTED_PROFILE
}
