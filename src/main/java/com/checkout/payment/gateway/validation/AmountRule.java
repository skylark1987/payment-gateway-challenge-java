package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.List;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Ensures the amount is a positive integer in the currency's minor unit. */
@Component
@Order(4)
public class AmountRule implements PaymentValidationRule {

  static final String ERROR = "Amount must be a positive integer in the minor currency unit";

  @Override
  public List<String> validate(PostPaymentRequest request) {
    return request.getAmount() > 0 ? List.of() : List.of(ERROR);
  }
}
