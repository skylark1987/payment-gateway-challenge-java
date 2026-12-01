package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.ErrorCode;

/** Single error object returned to API clients: a stable code plus a human-readable message. */
public class ErrorResponse {

  private final String errorCode;
  private final String message;

  public ErrorResponse(ErrorCode errorCode) {
    this(errorCode, errorCode.message());
  }

  public ErrorResponse(ErrorCode errorCode, String message) {
    this.errorCode = errorCode.errorCode();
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
