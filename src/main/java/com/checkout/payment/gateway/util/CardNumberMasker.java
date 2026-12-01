package com.checkout.payment.gateway.util;

/**
 * Central place for handling card data. Only the last four digits may leave this class; full PANs
 * and CVVs are never returned or logged.
 */
public final class CardNumberMasker {

  private CardNumberMasker() {
  }

  public static int lastFourAsNumber(String cardNumber) {
    return Integer.parseInt(lastFour(cardNumber));
  }

  public static String lastFour(String cardNumber) {
    return cardNumber.substring(cardNumber.length() - 4);
  }

  public static String mask(String cardNumber) {
    return cardNumber == null ? "<none>" : "****" + lastFour(cardNumber);
  }
}
