package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;

/** Thrown when request validation fails and the bank must not be called. A 4XX terminal failure. */
public class PaymentRejectedException extends RuntimeException implements NonRetryableFailure {

  public PaymentRejectedException(String message) {
    super(message);
  }

  @Override
  public ErrorCode errorCode() {
    return ErrorCode.PAYMENT_REJECTED;
  }
}
