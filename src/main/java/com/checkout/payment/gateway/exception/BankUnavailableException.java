package com.checkout.payment.gateway.exception;

/**
 * Thrown when the acquiring bank cannot be reached or returns a non-success response.
 *
 * <p>Transient by design: the gateway maps this to 503 and the message tells the client it is safe
 * to retry. The idempotency layer keeps the key as {@code RETRYABLE} with the original payment id,
 * so a retry re-attempts authorization with the same bank idempotency key.
 */
public class BankUnavailableException extends BankException implements RetryableFailure {

  public BankUnavailableException(String message) {
    super(message);
  }
}
