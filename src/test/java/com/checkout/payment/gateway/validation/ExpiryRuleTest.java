package com.checkout.payment.gateway.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Demonstrates that time-dependent validation is deterministic via an injected clock. */
class ExpiryRuleTest {

  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2030-01-15T00:00:00Z"), ZoneOffset.UTC);

  private final ExpiryRule rule = new ExpiryRule(FIXED_CLOCK);

  @Test
  void currentMonthIsStillValid() {
    assertThat(rule.validate(request(1, 2030))).isEmpty();
  }

  @Test
  void futureMonthIsValid() {
    assertThat(rule.validate(request(2, 2030))).isEmpty();
    assertThat(rule.validate(request(1, 2031))).isEmpty();
  }

  @Test
  void previousMonthIsExpired() {
    assertThat(rule.validate(request(12, 2029)))
        .containsExactly("Expiry month/year must be in the future");
  }

  @Test
  void invalidMonthAndMissingYearAreReportedTogether() {
    assertThat(rule.validate(request(0, 0)))
        .containsExactly(
            "Expiry month must be between 1 and 12",
            "Expiry year is required");
  }

  private PostPaymentRequest request(int month, int year) {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber("2222405343248877");
    request.setExpiryMonth(month);
    request.setExpiryYear(year);
    request.setCurrency("GBP");
    request.setAmount(100);
    request.setCvv("123");
    return request;
  }
}
