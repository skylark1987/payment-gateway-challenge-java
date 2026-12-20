package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;

/**
 * Carries the stored error code of a terminal {@code FAILED} idempotency key. Thrown by the service
 * when a retry comes back with the same key; the web layer maps the code to the response.
 */
public class ReplayedFailureException extends RuntimeException {

  private final ErrorCode errorCode;

  public ReplayedFailureException(ErrorCode errorCode) {
    super("Replaying failed attempt: " + errorCode);
    this.errorCode = errorCode;
  }

  public ErrorCode errorCode() {
    return errorCode;
  }
}
