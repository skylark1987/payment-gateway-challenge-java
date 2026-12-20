package com.checkout.payment.gateway.enums;

/**
 * Stable, machine-readable error codes exposed to API clients: the enum {@code name()} is the
 * code, paired with a default human-readable message.
 *
 * <p>The HTTP status is deliberately not part of this enum. A code describes <em>what happened</em>;
 * the status is a transport concern decided by {@code CommonExceptionHandler} at the web boundary.
 * Keeping them separate means the same code can be reused in logs, metrics or async messages
 * without dragging an HTTP dependency along.
 *
 * <p>The prefix acts as the domain marker (for example {@code BANK_*} or {@code PAYMENT_*}), so
 * callers can group errors by source without a separate field.
 */
public enum ErrorCode {

  PAYMENT_REJECTED("Payment rejected"),
  IDEMPOTENCY_KEY_REQUIRED("Idempotency-Key header is required"),
  IDEMPOTENCY_KEY_CONFLICT("Idempotency key was already used with a different request"),
  IDEMPOTENCY_KEY_IN_PROGRESS("A payment with this idempotency key is still being processed"),
  PAYMENT_NOT_FOUND("Payment not found"),
  INVALID_PAYMENT_ID("Invalid payment id"),
  MALFORMED_REQUEST("Malformed payment request"),
  UNAUTHENTICATED("Authentication required"),
  FORBIDDEN("Insufficient role for this operation"),
  BANK_UNAVAILABLE("Payment could not be processed, please retry later"),
  RETRY_EXHAUSTED("Payment could not be processed after the maximum number of retries"),
  BANK_REQUEST_INVALID("Bank rejected the request"),
  UNEXPECTED_ERROR("Unexpected error");

  private final String message;

  ErrorCode(String message) {
    this.message = message;
  }

  public String message() {
    return message;
  }
}
