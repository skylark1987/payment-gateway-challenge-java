package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Checks that the PAN is a 14-19 digit string, as required by the challenge. */
@Component
@Order(1)
public class CardNumberRule implements PaymentValidationRule {

  private static final Pattern NUMERIC = Pattern.compile("\\d+");
  static final String ERROR = "Card number must contain 14 to 19 numeric characters";

  @Override
  public Optional<String> validate(PostPaymentRequest request) {
    String cardNumber = request.getCardNumber();
    boolean valid = cardNumber != null
        && cardNumber.length() >= 14
        && cardNumber.length() <= 19
        && NUMERIC.matcher(cardNumber).matches();
    return valid ? Optional.empty() : Optional.of(ERROR);
  }
}
