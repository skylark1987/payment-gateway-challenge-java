package com.checkout.payment.gateway.exception;

/** Base type for failures reported by the acquiring bank or its transport. */
public abstract class BankException extends RuntimeException {

  protected BankException(String message) {
    super(message);
  }
}
