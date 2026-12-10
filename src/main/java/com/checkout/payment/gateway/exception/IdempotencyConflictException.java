package com.checkout.payment.gateway.exception;

/** Thrown when an Idempotency-Key is reused with a different request body. */
public class IdempotencyConflictException extends RuntimeException {
}
