package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.model.ErrorOutcome;

/**
 * Carries the error response stored for a terminal {@code FAILED} idempotency key. Thrown from the
 * idempotency check so the web layer can return exactly the first attempt's status and error body.
 */
public class ReplayedFailureException extends RuntimeException {

  private final ErrorOutcome failure;

  public ReplayedFailureException(ErrorOutcome failure) {
    super("Replaying failed attempt: " + failure.errorCode());
    this.failure = failure;
  }

  public ErrorOutcome failure() {
    return failure;
  }
}
