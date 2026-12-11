package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.ErrorCode;

/** The error response of a terminal failure, stored so a retry can replay it verbatim. */
public record ErrorOutcome(int status, String errorCode, String message) {

  public ErrorOutcome(int status, ErrorCode code, String message) {
    this(status, code.name(), message);
  }

  public ErrorResponse toResponse() {
    return new ErrorResponse(ErrorCode.valueOf(errorCode), message);
  }
}
