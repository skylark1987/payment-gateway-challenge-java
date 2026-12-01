package com.checkout.payment.gateway.exception;

/** The client supplied a malformed Idempotency-Key header. */
public class InvalidIdempotencyKeyException extends RuntimeException {

  public InvalidIdempotencyKeyException() {
    super("Invalid Idempotency-Key header");
  }
}
