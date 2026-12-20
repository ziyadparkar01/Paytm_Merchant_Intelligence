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

  /** legacy action code kept for pre-Phase-2 rows */
  @Deprecated
  public static final String LEGACY_NO_ACTION_EXEMPT = "NO_ACTION_EXEMPT";

  public static final Set<String> ALLOWED_ACTIONS = Set.of(
      "UPI_EMI",
      "HIGH_TICKET_REVIEW",
      "WORKING_CAPITAL_CREDIT",
      "INSTANT_SETTLEMENT",
      "STABLE_HEALTHY_ACCEPTANCE",
      LEGACY_NO_ACTION_EXEMPT,
      "NO_ACTION",
      "INSUFFICIENT_DATA"
  );

  /**
   * Affirmative cash-substitution assertions that are not supported by a digital ledger alone.
   * Hedged/negative forms are screened out before these are applied.
   */
  private static final List<Pattern> UNSUPPORTED_CASH_CLAIM_PATTERNS = List.of(
      Pattern.compile("customers?\\s+switched\\s+to\\s+(?:offline\\s+)?cash"),
      Pattern.compile("customers?\\s+(?:moved|shifted|migrated|went)\\s+to\\s+(?:offline\\s+)?cash"),
      Pattern.compile("\\b(?:moved|switched|shifted)\\s+to\\s+(?:offline\\s+)?cash\\b"),
      Pattern.compile("\\bpaid\\s+(?:in|with)\\s+cash\\s+instead\\b"),
      Pattern.compile("\\b(?:pay|paying|paid)\\s+cash\\s+instead\\b"),
      Pattern.compile("\\b(?:switch|shift|move)\\s+to\\s+cash\\b")
  );

  private static final List<String> CASH_CLAIM_HEDGE_MARKERS = List.of(
      "cannot be concluded", "can not be concluded", "can't be concluded",
      "cannot conclude", "not present", "no evidence", "no cash",
      "not observed", "not in the ledger", "not supported", "unconfirmed",
      "hypothesis", "may", "might", "possible", "unproven", "not proven"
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

  /**
   * Blocks deterministic cash-substitution claims when the uploaded ledger contains no cash
   * evidence. Hedged or explicitly negative statements ("cannot be concluded", "not present",
   * "no evidence") remain permissible because they do not assert an unsupported fact.
   *
   * @param text                  free-form explanation to screen
   * @param cashEvidencePresent   true when the uploaded ledger actually contains cash/counter tenders
   */
  public static void assertNoUnsupportedCashClaim(String text, boolean cashEvidencePresent) {
    if (cashEvidencePresent || text == null || text.isBlank()) {
      return;
    }
    String normalized = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    for (String hedge : CASH_CLAIM_HEDGE_MARKERS) {
      if (normalized.contains(hedge)) {
        return;
      }
    }
    for (Pattern forbidden : UNSUPPORTED_CASH_CLAIM_PATTERNS) {
      if (forbidden.matcher(normalized).find()) {
        throw new IllegalStateException(
            "Compliance guardrail (RBI/NPCI/DPDP policy) blocked an unsupported cash claim "
                + "without cash evidence in the uploaded digital ledger: " + text);
      }
    }
  }

  /**
   * Non-throwing compliance check for free-form AI assistant replies, blocking blank replies,
   * RBI/NPCI zero-surcharge or bill-splitting violations, and unsupported cash claims.
   */
  public static boolean isSafeAssistantOutput(String text, boolean cashEvidencePresent) {
    if (text == null || text.isBlank()) {
      return false;
    }
    if (containsForbiddenPrescriptivePattern(text)) {
      return false;
    }
    try {
      assertNoUnsupportedCashClaim(text, cashEvidencePresent);
      return true;
    } catch (IllegalStateException ex) {
      return false;
    }
  }

  private static void checkField(String fieldName, String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException("AI response missing required field: " + fieldName);
    }
    if (containsForbiddenPrescriptivePattern(value)) {
      throw new IllegalStateException(
          "Compliance guardrail rejected AI recommendation violating RBI/NPCI zero-surcharge & non-splitting policy.");
    }
  }

  private static boolean containsForbiddenPrescriptivePattern(String value) {
    String normalized = value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    for (Pattern forbidden : FORBIDDEN_PRESCRIPTIVE_PATTERNS) {
      if (forbidden.matcher(normalized).find()) {
        return true;
      }
    }
    return false;
  }
}
