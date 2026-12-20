package com.checkout.payment.gateway.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentPropertiesTest {

  @Test
  void normalizesConfiguredCodes() {
    assertThat(new PaymentProperties(List.of(" eur ", "gbp")).supportedCurrencies())
        .containsExactly("EUR", "GBP");
  }

  @Test
  void rejectsMoreThanThreeCodes() {
    assertThatThrownBy(() -> new PaymentProperties(List.of("EUR", "GBP", "USD", "JPY")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no more than 3");
  }

  @Test
  void rejectsMalformedOrNonPayableCodes() {
    assertThatThrownBy(() -> new PaymentProperties(List.of("POUND")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("3-letter ISO");
    assertThatThrownBy(() -> new PaymentProperties(List.of("XXX")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("payable ISO 4217");
  }

  @Test
  void rejectsEmptyConfiguration() {
    assertThatThrownBy(() -> new PaymentProperties(List.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("must not be empty");
  }
}
