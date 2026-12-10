package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.ErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Single error object returned to API clients: a stable code plus a human-readable message.
 *
 * <p>The code is the enum name (machine contract); the message is best-effort and deliberately
 * generic for bank/unexpected failures so internal details never reach the caller.
 */
@Schema(description = "Uniform error response for every 4xx/5xx failure. The code is stable; the message may change.")
public class ErrorResponse {

  @Schema(description = "Stable machine-readable error code",
      example = "BANK_UNAVAILABLE",
      allowableValues = {"PAYMENT_REJECTED", "IDEMPOTENCY_KEY_CONFLICT",
          "IDEMPOTENCY_KEY_IN_PROGRESS", "PAYMENT_NOT_FOUND", "INVALID_PAYMENT_ID",
          "MALFORMED_REQUEST", "UNAUTHENTICATED", "FORBIDDEN", "BANK_UNAVAILABLE",
          "BANK_REQUEST_INVALID", "UNEXPECTED_ERROR"})
  private final String errorCode;

  @Schema(description = "Human-readable message; generic for bank and unexpected failures to avoid leaking details",
      example = "Payment could not be processed, please retry later")
  private final String message;

  public ErrorResponse(ErrorCode errorCode) {
    this(errorCode, errorCode.message());
  }

  public ErrorResponse(ErrorCode errorCode, String message) {
    this.errorCode = errorCode.name();
    this.message = message;
  }

  public String getErrorCode() {
    return errorCode;
  }

  public String getMessage() {
    return message;
  }

  @Override
  public String toString() {
    return "ErrorResponse{" +
        "errorCode='" + errorCode + '\'' +
        ", message='" + message + '\'' +
        '}';
  }
}
