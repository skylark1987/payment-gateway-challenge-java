package com.checkout.payment.gateway.exception;

/** Thrown when the acquiring bank cannot be reached or returns a non-success response. */
public class BankUnavailableException extends BankException {

  public BankUnavailableException(String message) {
    super(message);
  }
}
