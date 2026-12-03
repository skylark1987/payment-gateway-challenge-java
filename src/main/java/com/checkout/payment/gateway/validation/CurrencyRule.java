package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.configuration.PaymentProperties;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import java.util.List;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Restricts the merchant to the currency codes configured by the acquirer. */
@Component
@Order(3)
public class CurrencyRule implements PaymentValidationRule {

  static final String FORMAT_ERROR = "Currency must be a 3-letter ISO currency code";

  private final List<String> supported;

  public CurrencyRule(PaymentProperties properties) {
    this.supported = List.copyOf(properties.supportedCurrencies());
  }

  private String unsupportedError() {
    return "Unsupported currency; supported codes are " + String.join(", ", supported);
  }

  @Override
  public Optional<String> validate(PostPaymentRequest request) {
    String currency = request.getCurrency();
    if (currency == null || !currency.trim().matches("[A-Za-z]{3}")) {
      return Optional.of(FORMAT_ERROR);
    }
    if (!supported.contains(CurrencyNormalizer.normalize(currency))) {
      return Optional.of(unsupportedError());
    }
    return Optional.empty();
  }
}
