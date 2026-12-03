package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Ensures the CVV is a 3-4 digit string, preserving leading zeros. */
@Component
@Order(5)
public class CvvRule implements PaymentValidationRule {

  static final String ERROR = "CVV must contain 3 or 4 numeric characters";

  @Override
  public Optional<String> validate(PostPaymentRequest request) {
    String cvv = request.getCvv();
    return cvv != null && cvv.matches("\\d{3,4}") ? Optional.empty() : Optional.of(ERROR);
  }
}
