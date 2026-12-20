package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.YearMonth;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Business rule: expiry must not be in the past. Month/year shape is already enforced by the spec
 * ({@code @Min/@Max/@NotNull}) before this rule runs, so only the calendar decision lives here.
 */
@Component
@Order(1)
public class ExpiryRule implements PaymentValidationRule {

  static final String PAST_ERROR = "Expiry month/year must be in the future";

  private final Clock clock;

  public ExpiryRule(Clock clock) {
    this.clock = clock;
  }

  @Override
  public Optional<String> validate(PostPaymentRequest request) {
    YearMonth expiry = YearMonth.of(request.getExpiryYear(), request.getExpiryMonth());
    // A card is valid through the end of its expiry month, so "before this month" means expired.
    if (expiry.isBefore(YearMonth.now(clock))) {
      return Optional.of(PAST_ERROR);
    }
    return Optional.empty();
  }
}
