package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.configuration.PaymentProperties;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import java.util.List;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Business rule: restrict the merchant to the currency codes configured by the acquirer. The
 * 3-letter shape is already enforced by the spec's {@code @Pattern}, and each configured code is
 * checked with {@code CurrencySupport} at startup, so only the allowlist decision lives here.
 */
@Component
@Order(2)
public class CurrencyRule implements PaymentValidationRule {

  private final List<String> supported;

  public CurrencyRule(PaymentProperties properties) {
    this.supported = List.copyOf(properties.supportedCurrencies());
  }

  private String unsupportedError() {
    return "Unsupported currency; supported codes are " + String.join(", ", supported);
  }

  @Override
  public Optional<String> validate(PostPaymentRequest request) {
    String currency = CurrencyNormalizer.normalize(request.getCurrency());
    return supported.contains(currency) ? Optional.empty() : Optional.of(unsupportedError());
  }
}
