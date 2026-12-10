package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.Optional;

/**
 * One validation concern. Returns its first error, or empty when the request is valid.
 *
 * <p>Each implementation is a Spring bean with an {@code @Order}, so the composite reports errors
 * in a predictable sequence and stops at the first one instead of collecting an error list.
 */
public interface PaymentValidationRule {

  Optional<String> validate(PostPaymentRequest request);
}
