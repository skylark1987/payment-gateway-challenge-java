package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.util.List;

/**
 * One validation concern. Implementations return all errors they detect for that concern, or an
 * empty list when the request is valid.
 *
 * <p>Adding a new rule (for example Luhn checksum or BIN allow-listing) only requires a new
 * implementation of this interface; no existing class needs to be modified. That is the Open/Closed
 * Principle applied to validation.
 */
public interface PaymentValidationRule {

  List<String> validate(PostPaymentRequest request);
}
