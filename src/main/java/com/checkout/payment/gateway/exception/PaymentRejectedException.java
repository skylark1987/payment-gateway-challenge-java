package com.checkout.payment.gateway.exception;

/** Thrown when request validation fails and the bank must not be called. */
public class PaymentRejectedException extends RuntimeException {

  public PaymentRejectedException(String message) {
    super(message);
  }
}
