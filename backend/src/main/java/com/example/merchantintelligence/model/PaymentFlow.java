package com.example.merchantintelligence.model;

import java.util.Locale;

/**
 * Explicit payment-flow / checkout surface classification, independent of payment method
 * (UPI/CARD) and payment provider (PAYTM/OTHER_UPI_PROVIDER).
 * Never inferred from paymentMethod == "UPI" or provider alone.
 */
public enum PaymentFlow {
  QR,
  POS_CARD_MACHINE,
  PAYMENT_LINK,
  PG_CHECKOUT,
  OTHER_CHANNEL,
  UNKNOWN;

  public static PaymentFlow parseExplicit(String rawFlow) {
    if (rawFlow == null || rawFlow.isBlank()) {
      return UNKNOWN;
    }
    String norm = rawFlow.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    return switch (norm) {
      case "QR", "STATIC_QR", "DYNAMIC_QR", "UPI_QR", "PAYTM_QR", "SOUNDBOX_QR" -> QR;
      case "POS", "POS_CARD_MACHINE", "EDC", "CARD_MACHINE", "TERMINAL", "TAP_TO_PAY" ->
          POS_CARD_MACHINE;
      case "PAYMENT_LINK", "LINK", "SMS_LINK", "WHATSAPP_LINK", "INVOICE_LINK" -> PAYMENT_LINK;
      case "PG_CHECKOUT", "PAYMENT_GATEWAY", "GATEWAY", "CHECKOUT", "WEB_CHECKOUT", "SDK_CHECKOUT" ->
          PG_CHECKOUT;
      case "OTHER", "OTHER_CHANNEL", "API_COLLECT", "SUBSCRIPTION" -> OTHER_CHANNEL;
      default -> UNKNOWN;
    };
  }
}
