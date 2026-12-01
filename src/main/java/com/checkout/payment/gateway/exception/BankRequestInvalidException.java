package com.checkout.payment.gateway.exception;

/**
 * The bank answered 400: the request our gateway sent is missing required fields. Retrying the
 * same request will not help; the gateway maps this to HTTP 400 with a distinct error code.
 */
public class BankRequestInvalidException extends BankException {

  public BankRequestInvalidException(String message) {
    super(message);
  }
}
