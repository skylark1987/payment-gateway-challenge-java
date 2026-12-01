package com.checkout.payment.gateway.util;

import java.util.Locale;

/** Stateless helper that puts merchant-supplied currency codes into one canonical form. */
public final class CurrencyNormalizer {

  private CurrencyNormalizer() {}

  public static String normalize(String currency) {
    return currency.trim().toUpperCase(Locale.ROOT);
  }
}
