package com.checkout.payment.gateway.exception;

/**
 * Thrown when a payment request omits the mandatory {@code Idempotency-Key} header. Without a key a
 * request cannot be deduplicated or recovered, so it is rejected before any state is reserved.
 */
public class IdempotencyKeyRequiredException extends RuntimeException {

  public IdempotencyKeyRequiredException() {
    super("Idempotency-Key header is required");
  }
}
