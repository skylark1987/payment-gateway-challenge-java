package com.checkout.payment.gateway.exception;

import java.util.UUID;

/**
 * Another request with the same Idempotency-Key is still being processed. Maps to
 * {@code 409 IDEMPOTENCY_KEY_IN_PROGRESS}; the id stays on the exception for logs and assertions,
 * but is not exposed to clients.
 */
public class IdempotencyInProgressException extends RuntimeException {

  private final UUID paymentId;

  public IdempotencyInProgressException(UUID paymentId) {
    super("Payment " + paymentId + " is still being processed");
    this.paymentId = paymentId;
  }

  public UUID getPaymentId() {
    return paymentId;
  }
}
