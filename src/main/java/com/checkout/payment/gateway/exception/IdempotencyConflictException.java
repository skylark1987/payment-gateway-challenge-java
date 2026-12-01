package com.checkout.payment.gateway.exception;

/** The same idempotency key was reused with a different request payload. */
public class IdempotencyConflictException extends RuntimeException {

  public IdempotencyConflictException() {
    super("Idempotency key reused with a different request");
  }
}
