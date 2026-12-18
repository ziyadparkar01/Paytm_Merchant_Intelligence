package com.example.merchantintelligence.model;

import java.util.Locale;

/**
 * Explicit payment-provider classification distinct from payment method (UPI/CARD/etc.).
 * Never inferred from paymentMethod == "UPI" or free-text customer descriptions.
 */
public enum PaymentProvider {
  PAYTM,
  OTHER_UPI_PROVIDER,
  BANK_APPLICATION,
  OTHER_PROCESSOR,
  UNKNOWN;

  public static PaymentProvider parseExplicit(String raw) {
    if (raw == null || raw.isBlank()) {
      return UNKNOWN;
    }
    String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    return switch (norm) {
      case "PAYTM", "PAYTM_UPI", "PAYTM_QR", "PAYTM_PG", "PAYTM_WALLET" -> PAYTM;
      case "OTHER_UPI_PROVIDER", "GPAY", "GOOGLE_PAY", "PHONEPE", "BHIM", "AMAZON_PAY", "CRED" ->
          OTHER_UPI_PROVIDER;
      case "BANK_APPLICATION", "BANK_APP", "YONO", "IMOBILE", "HDFC_PAYZAPP" -> BANK_APPLICATION;
      case "OTHER_PROCESSOR", "RAZORPAY", "CASHFREE", "BILLDESK", "CCAVENUE", "STRIPE", "PINE_LABS" ->
          OTHER_PROCESSOR;
      default -> UNKNOWN;
    };
  }
}
