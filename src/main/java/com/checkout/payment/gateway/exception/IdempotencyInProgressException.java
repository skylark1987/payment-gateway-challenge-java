package com.checkout.payment.gateway.exception;

/**
 * Thrown when an Idempotency-Key is already reserved but its payment is not finished yet.
 *
 * <p>This is a transient state: the first attempt owns the key and is still calling the bank.
 * Failing fast with 409 avoids holding a second request thread open waiting on that bank call.
 * A safe client retries after a short delay; unlike a conflict, the same key is still meaningful
 * when the first attempt completes (replay), fails terminally (failure replay) or becomes RETRYABLE
 * (a retry can take ownership).
 */
public class IdempotencyInProgressException extends RuntimeException {
}
