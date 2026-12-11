package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.model.ErrorOutcome;

/**
 * Marker for terminal failures that a retry with the same key cannot fix — the 4XX client errors.
 *
 * <p>Everything else is treated as retryable by default. A marked failure moves the key to
 * {@code FAILED} and replays {@link #errorOutcome()} on a retry instead of calling the bank again.
 * Each implementation declares its own response, so adding a terminal failure needs no change to
 * the service and cannot accidentally inherit a misleading default.
 */
public interface NonRetryableFailure {

  ErrorOutcome errorOutcome();
}
