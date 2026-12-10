package com.checkout.payment.gateway.exception;

/** Thrown when an Idempotency-Key is already reserved but its payment is not finished yet. */
public class IdempotencyInProgressException extends RuntimeException {
}
