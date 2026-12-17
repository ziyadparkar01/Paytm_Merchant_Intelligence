package com.example.merchantintelligence.service;

import java.util.Map;
import java.util.Set;

/**
 * Single source of truth for the decision thresholds and lifecycle transition rules used by
 * the analysis engine and the Copilot service.
 */
public final class DecisionThresholds {

  private DecisionThresholds() {
  }

  public static final int MIN_TXNS_FOR_INFERENCE = 5;
  public static final int MIN_DAYS_FOR_INFERENCE = 2;
  public static final int HEALTHY_MIN_TXNS = 12;
  public static final int HEALTHY_MIN_DAYS = 7;
  public static final int CREDIT_MIN_DAYS = 14;
  public static final int CREDIT_MIN_TXNS = 20;
  public static final double CREDIT_MAX_FAIL_SHARE = 0.15;
  public static final double CREDIT_MIN_MONTHLY_INR = 40_000.0;
  public static final double STABLE_MAX_FAIL_SHARE = 0.08;
  public static final double STABLE_MAX_HT_FAIL_SHARE = 0.12;
  public static final double SETTLEMENT_PENDING_MIN_INR = 2_000.0;
  public static final double SETTLEMENT_DELAY_MIN_HOURS = 30.0;
  public static final double HIGH_TICKET_INR = 2_000.0;
  public static final double ELIGIBILITY_MONTHLY_MIN_INR = 100_000.0;
  public static final double MDR_SCENARIO_RATE = 0.003;
  public static final double MAX_VALID_Z_DEFAULT = 4.5;
  public static final double MIN_CONF_DEFAULT = 0.55;
  public static final double MIN_MARGIN_DEFAULT = 0.15;
  public static final double CLUSTER_P95_DEFAULT = 3.5388;
  public static final double CLUSTER_P99_DEFAULT = 4.4139;

  public static final Map<String, Set<String>> ALLOWED_TRANSITIONS = Map.of(
      "PENDING_APPROVAL", Set.of("APPROVED", "REJECTED"),
      "APPROVED", Set.of("ACTIVATED"),
      "ACTIVATED", Set.of("COMPLETED")
  );

  public enum LifecycleTarget {
    APPROVE, REJECT, ACTIVATE, COMPLETE
  }

  public static String targetStatus(LifecycleTarget target) {
    return switch (target) {
      case APPROVE -> "APPROVED";
      case REJECT -> "REJECTED";
      case ACTIVATE -> "ACTIVATED";
      case COMPLETE -> "COMPLETED";
    };
  }

  public static boolean isAllowed(String fromStatus, String toStatus) {
    if (fromStatus == null || toStatus == null) {
      return false;
    }
    Set<String> targets = ALLOWED_TRANSITIONS.get(fromStatus);
    return targets != null && targets.contains(toStatus);
  }
}
