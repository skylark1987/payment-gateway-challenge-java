package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;

/**
 * The bank answered 400: the request our gateway sent is missing required fields. Retrying the
 * same request will not help; the gateway maps this to HTTP 400 with a distinct error code.
 */
public class BankRequestInvalidException extends BankException implements NonRetryableFailure {

  public BankRequestInvalidException(String message) {
    super(message);
  }

  @Override
  public ErrorCode errorCode() {
    return ErrorCode.BANK_REQUEST_INVALID;
  }
}
