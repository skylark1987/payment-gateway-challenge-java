package com.checkout.payment.gateway.util;

import java.util.Locale;

/** Stateless helper that puts merchant-supplied currency codes into one canonical form. */
public final class CurrencyNormalizer {

  private CurrencyNormalizer() {}

  /**
   * One canonical form for every currency code. {@code Locale.ROOT} avoids locale-specific casing
   * (for example Turkish dotted-i), and callers validate the 3-letter shape separately. Applied at
   * the config, validation and bank-mapping boundaries so "gbp" and "GBP" never diverge.
   */
  public static String normalize(String currency) {
    return currency.trim().toUpperCase(Locale.ROOT);
  }
}
