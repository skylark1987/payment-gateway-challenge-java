package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.model.ErrorOutcome;
import org.springframework.http.HttpStatus;

/** Thrown when request validation fails and the bank must not be called. A 4XX terminal failure. */
public class PaymentRejectedException extends RuntimeException implements NonRetryableFailure {

  public PaymentRejectedException(String message) {
    super(message);
  }

  @Override
  public ErrorOutcome errorOutcome() {
    return new ErrorOutcome(HttpStatus.BAD_REQUEST.value(), ErrorCode.PAYMENT_REJECTED,
        getMessage());
  }
}
