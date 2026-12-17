package com.example.merchantintelligence.service;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Programmatic RBI / NPCI / DPDP compliance guardrail enforcing that no AI recommendation
 * ever suggests customer surcharging, cash coercion, or bill splitting below ₹2,000.
 */
public final class ComplianceGuardrail {

  public static final Set<String> ALLOWED_ACTIONS = Set.of(
      "UPI_EMI",
      "WORKING_CAPITAL_CREDIT",
      "INSTANT_SETTLEMENT",
      "NO_ACTION_EXEMPT",
      "NO_ACTION",
      "INSUFFICIENT_DATA"
  );

  private static final List<Pattern> FORBIDDEN_PRESCRIPTIVE_PATTERNS = List.of(
      Pattern.compile("(?:add|charge|pass|apply|collect|impose|levy)\\s+(?:a\\s+)?(?:\\d+(?:\\.\\d+)?%?\\s*)?(?:surcharge|convenience fee|extra fee|mdr(?:\\s+fee)?)(?:\\s+of\\s+[0-9.]+%?)?\\s+(?:to|on|onto|from)\\s+(?:the\\s+)?(?:customer|customers|buyer|buyers|payer|client)"),
      Pattern.compile("surcharge\\s+(?:the\\s+)?(?:customer|customers|buyer|buyers|payer)"),
      Pattern.compile("(?:pass|shift|recover)\\s+(?:the\\s+)?mdr\\s+(?:cost|fee|charges)?\\s*(?:onto|to|from)\\s+(?:the\\s+)?(?:customer|customers|buyer|buyers)"),
      Pattern.compile("split\\s+(?:the\\s+|a\\s+|large\\s+)?(?:bill|bills|payment|payments|transaction|transactions|invoice)"),
      Pattern.compile("break\\s+(?:payments?|bills?|transactions?)\\s+(?:under|below|into)\\s*(?:₹|rs\\.?|inr)?\\s*2,?000"),
      Pattern.compile("(?:ask|tell|encourage|push)\\s+(?:customers?|buyers?)\\s+to\\s+pay\\s+(?:in\\s+|with\\s+)?cash"),
      Pattern.compile("discourage\\s+(?:digital|upi)\\s+payment"),
      Pattern.compile("(?<!not\\s)guaranteed\\s+(?:revenue|profit|return|returns|savings|uplift|recovery)")
  );

  private ComplianceGuardrail() {
  }

  public static void assertCompliant(
      String recommendedAction,
      String whyExplanation,
      String actionTitle,
      String actionRationale,
      String merchantBenefitSummary) {
    if (recommendedAction == null || !ALLOWED_ACTIONS.contains(recommendedAction.trim().toUpperCase(Locale.ROOT))) {
      throw new IllegalStateException(
          "Compliance guardrail blocked unsupported AI action: " + recommendedAction);
    }

    checkField("whyExplanation", whyExplanation);
    checkField("actionTitle", actionTitle);
    checkField("actionRationale", actionRationale);
    checkField("merchantBenefitSummary", merchantBenefitSummary);
  }

  private static void checkField(String fieldName, String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("AI response missing required field: " + fieldName);
    }
    String normalized = value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    for (Pattern forbidden : FORBIDDEN_PRESCRIPTIVE_PATTERNS) {
      if (forbidden.matcher(normalized).find()) {
        throw new IllegalStateException(
            "Compliance guardrail rejected AI recommendation violating RBI/NPCI zero-surcharge & non-splitting policy.");
      }
    }
  }
}
