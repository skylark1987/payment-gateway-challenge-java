package com.checkout.payment.gateway.exception;

/**
 * Thrown when an Idempotency-Key is reused with a different request body.
 *
 * <p>This is a permanent caller error: the key is bound to the first body by its fingerprint and
 * will never be replayed for a different one. Retrying with the same body will still return 409;
 * the caller must use a new key for a genuinely different payment.
 */
public class IdempotencyConflictException extends RuntimeException {
}
