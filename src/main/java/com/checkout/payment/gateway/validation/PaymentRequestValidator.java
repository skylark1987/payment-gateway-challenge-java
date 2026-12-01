package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Composite validator: runs every rule and collects the errors. It owns no validation logic and no
 * currency knowledge — adding, removing or reordering a rule never changes this class (Open/Closed).
 */
@Component
public class PaymentRequestValidator {

  private final List<PaymentValidationRule> rules;

  public PaymentRequestValidator(List<PaymentValidationRule> rules) {
    this.rules = List.copyOf(rules);
  }

  public List<String> validate(PostPaymentRequest request) {
    if (request == null) {
      return List.of("Payment request is required");
    }
    List<String> errors = new ArrayList<>();
    for (PaymentValidationRule rule : rules) {
      errors.addAll(rule.validate(request));
    }
    return errors;
  }
}
