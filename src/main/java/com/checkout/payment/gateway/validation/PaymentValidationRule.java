package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.Optional;

/** One validation concern. Returns its first error, or empty when the request is valid. */
public interface PaymentValidationRule {

  Optional<String> validate(PostPaymentRequest request);
}
