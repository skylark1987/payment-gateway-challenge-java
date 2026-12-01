package com.checkout.payment.gateway.enums;

/**
 * Stable, machine-readable error codes exposed to API clients: an identifier plus a default
 * human-readable message.
 *
 * <p>The HTTP status is deliberately not part of this enum. A code describes <em>what happened</em>;
 * the status is a transport concern decided by {@code CommonExceptionHandler} at the web boundary.
 * Keeping them separate means the same code can be reused in logs, metrics or async messages
 * without dragging an HTTP dependency along.
 *
 * <p>The prefix acts as the domain marker (for example {@code BANK_*}, {@code PAYMENT_*},
 * {@code IDEMPOTENCY_*}), so callers can group errors by source without a separate field.
 */
public enum ErrorCode {

  PAYMENT_REJECTED("PAYMENT_REJECTED", "Payment rejected"),
  PAYMENT_NOT_FOUND("PAYMENT_NOT_FOUND", "Page not found"),
  INVALID_PAYMENT_ID("INVALID_PAYMENT_ID", "Invalid payment id"),
  MALFORMED_REQUEST("MALFORMED_REQUEST", "Malformed payment request"),
  INVALID_IDEMPOTENCY_KEY("INVALID_IDEMPOTENCY_KEY", "Invalid Idempotency-Key header"),
  IDEMPOTENCY_KEY_CONFLICT("IDEMPOTENCY_KEY_CONFLICT",
      "Idempotency key reused with a different request"),
  IDEMPOTENCY_KEY_IN_PROGRESS("IDEMPOTENCY_KEY_IN_PROGRESS",
      "Payment with this Idempotency-Key is still being processed"),
  UNAUTHENTICATED("UNAUTHENTICATED", "Authentication required"),
  FORBIDDEN("FORBIDDEN", "Merchant is not allowed to access this payment"),
  BANK_UNAVAILABLE("BANK_UNAVAILABLE", "Payment could not be processed, please retry later"),
  BANK_REQUEST_INVALID("BANK_REQUEST_INVALID", "Bank rejected the request"),
  UNEXPECTED_ERROR("UNEXPECTED_ERROR", "Unexpected error");

  private final String errorCode;
  private final String message;

  ErrorCode(String errorCode, String message) {
    this.errorCode = errorCode;
    this.message = message;
  }

  public String errorCode() {
    return errorCode;
  }

  public String message() {
    return message;
  }
}
