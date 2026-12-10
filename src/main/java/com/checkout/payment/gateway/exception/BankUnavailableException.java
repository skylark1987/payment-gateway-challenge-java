package com.checkout.payment.gateway.exception;

/**
 * Thrown when the acquiring bank cannot be reached or returns a non-success response.
 *
 * <p>Transient by design: the gateway maps this to 503 and the message tells the client it is safe
 * to retry. The idempotency layer releases the key on this path so a retry re-attempts authorization.
 */
public class BankUnavailableException extends BankException {

  public BankUnavailableException(String message) {
    super(message);
  }
}
