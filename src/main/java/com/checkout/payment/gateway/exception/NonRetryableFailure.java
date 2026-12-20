package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.enums.ErrorCode;

/**
 * Marker for terminal failures that a retry with the same key cannot fix — the 4XX client errors.
 *
 * <p>Everything else is treated as retryable by default. A marked failure moves the key to
 * {@code FAILED} and stores only {@link #errorCode()} in H2; later retries with the same key replay
 * that code instead of calling the bank again. The HTTP status and message are decided at the web
 * boundary from the code, not stored as a response snapshot.
 */
public interface NonRetryableFailure {

  ErrorCode errorCode();
}
