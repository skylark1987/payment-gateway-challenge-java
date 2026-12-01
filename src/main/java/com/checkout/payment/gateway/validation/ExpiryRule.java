package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Validates the expiry month/year against the current month using an injectable clock. */
@Component
@Order(2)
public class ExpiryRule implements PaymentValidationRule {

  static final String MONTH_ERROR = "Expiry month must be between 1 and 12";
  static final String YEAR_ERROR = "Expiry year is required";
  static final String PAST_ERROR = "Expiry month/year must be in the future";

  private final Clock clock;

  public ExpiryRule(Clock clock) {
    this.clock = clock;
  }

  @Override
  public List<String> validate(PostPaymentRequest request) {
    int month = request.getExpiryMonth();
    int year = request.getExpiryYear();
    List<String> errors = new ArrayList<>();

    if (month < 1 || month > 12) {
      errors.add(MONTH_ERROR);
    }
    if (year <= 0) {
      errors.add(YEAR_ERROR);
    }
    // A malformed month/year cannot form a YearMonth; report structural errors first.
    if (!errors.isEmpty()) {
      return errors;
    }

    YearMonth expiry = YearMonth.of(year, month);
    // A card is valid through the end of its expiry month, so "before this month" means expired.
    if (expiry.isBefore(YearMonth.now(clock))) {
      errors.add(PAST_ERROR);
    }
    return errors;
  }
}
