package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Composite validator: returns the first rule error, or empty when the request is valid.
 *
 * <p>Spring injects all {@link PaymentValidationRule} beans already sorted by {@code @Order}; the
 * composite just walks them and fails fast. Copying the list makes the rule set immutable after
 * startup, so validation is deterministic and thread-safe.
 */
@Component
public class PaymentRequestValidator {

  private final List<PaymentValidationRule> rules;

  public PaymentRequestValidator(List<PaymentValidationRule> rules) {
    this.rules = List.copyOf(rules);
  }

  public Optional<String> validate(PostPaymentRequest request) {
    if (request == null) {
      return Optional.of("Payment request is required");
    }
    for (PaymentValidationRule rule : rules) {
      Optional<String> error = rule.validate(request);
      if (error.isPresent()) {
        return error;
      }
    }
    return Optional.empty();
  }
}
