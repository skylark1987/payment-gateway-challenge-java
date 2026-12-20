package com.checkout.payment.gateway.configuration;

import com.checkout.payment.gateway.currency.CurrencySupport;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for the currency codes the gateway accepts.
 *
 * <p>The challenge allows at most three ISO currency codes. Configuration is validated at startup
 * with {@link CurrencySupport}, so a bad deployment fails fast instead of rejecting every payment
 * at runtime.
 */
@ConfigurationProperties(prefix = "payment")
public record PaymentProperties(List<String> supportedCurrencies) {

  public PaymentProperties {
    if (supportedCurrencies == null || supportedCurrencies.isEmpty()) {
      throw new IllegalArgumentException("payment.supported-currencies must not be empty");
    }
    if (supportedCurrencies.size() > 3) {
      throw new IllegalArgumentException(
          "payment.supported-currencies must contain no more than 3 codes");
    }
    Set<String> normalized = new LinkedHashSet<>();
    for (String code : supportedCurrencies) {
      if (code == null || !code.trim().matches("[A-Za-z]{3}")) {
        throw new IllegalArgumentException(
            "payment.supported-currencies must contain 3-letter ISO codes: " + code);
      }
      String canonical = CurrencyNormalizer.normalize(code);
      if (CurrencySupport.find(canonical).isEmpty()) {
        throw new IllegalArgumentException(
            "payment.supported-currencies must contain payable ISO 4217 codes: " + code);
      }
      normalized.add(canonical);
    }
    supportedCurrencies = List.copyOf(normalized);
  }
}
