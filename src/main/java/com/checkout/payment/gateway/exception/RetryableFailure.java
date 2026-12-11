package com.checkout.payment.gateway.exception;

/**
 * Marker for failures that may be safely retried with the same idempotency key and payment id.
 *
 * <p>The idempotency layer keeps the key in {@code RETRYABLE} instead of deleting it, so a later
 * retry reuses the original payment id and passes it to the bank as its idempotency key. New
 * transient failure types only need to implement this marker.
 */
public interface RetryableFailure {
}
