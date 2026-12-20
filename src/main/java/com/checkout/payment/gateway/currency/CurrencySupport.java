package com.checkout.payment.gateway.currency;

import com.neovisionaries.i18n.CurrencyCode;
import java.util.Optional;

/**
 * Resolves ISO 4217 codes that can represent a card payment.
 *
 * <p>The {@link CurrencyCode} enum also contains funds, precious metals and codes without a
 * defined minor unit. Those entries are not usable for a payment, so they are treated the same as
 * an unknown code. Keeping this decision in one place means the validation rule does not need a
 * hand-maintained allowlist.
 */
public final class CurrencySupport {

  private CurrencySupport() {
  }

  /**
   * Finds a payable currency by its three-letter ISO 4217 code.
   *
   * @param code the currency code, already normalized to uppercase by the caller
   * @return the matching currency, or empty when the code is unknown or not payable
   */
  public static Optional<CurrencyCode> find(String code) {
    CurrencyCode currency = CurrencyCode.getByCode(code);
    if (currency == null
        || currency.getMinorUnit() < 0
        || currency.isFund()
        || currency.isPreciousMetal()) {
      return Optional.empty();
    }
    return Optional.of(currency);
  }
}
