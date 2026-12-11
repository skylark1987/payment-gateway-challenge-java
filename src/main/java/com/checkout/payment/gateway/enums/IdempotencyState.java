package com.checkout.payment.gateway.enums;

/**
 * Lifecycle of one client idempotency key, persisted in H2.
 *
 * <ul>
 *   <li>{@code PROCESSING}: the key is owned; the bank call is in flight.</li>
 *   <li>{@code COMPLETED}: the successful response is stored and replayed on later requests.</li>
 *   <li>{@code RETRYABLE}: the attempt failed in a way a later client retry can fix; the same
 *       payment id is reused so the bank sees the same idempotency key.</li>
 *   <li>{@code FAILED}: a terminal failure; the original error response is stored and replayed on
 *       later requests with the same key.</li>
 * </ul>
 */
public enum IdempotencyState {
  PROCESSING,
  COMPLETED,
  RETRYABLE,
  FAILED
}
