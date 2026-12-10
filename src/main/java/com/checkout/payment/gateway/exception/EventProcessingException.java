package com.checkout.payment.gateway.exception;

/** Thrown when a payment cannot be found by its id; mapped to 404 PAYMENT_NOT_FOUND. */
public class EventProcessingException extends RuntimeException {

  public EventProcessingException(String message) {
    super(message);
  }
}
