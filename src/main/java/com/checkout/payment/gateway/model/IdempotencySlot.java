package com.checkout.payment.gateway.model;

import java.util.Objects;
import java.util.UUID;

/**
 * An immutable reservation of an idempotency key. The payment id is allocated before the bank is
 * called, so a concurrent caller can return it immediately. The fingerprint detects a reused key
 * with a different request body; the result itself always comes from {@code PaymentsRepository}.
 */
public final class IdempotencySlot {

  private final UUID id;
  private final String requestFingerprint;

  public IdempotencySlot(UUID id, String requestFingerprint) {
    this.id = Objects.requireNonNull(id, "id");
    this.requestFingerprint = Objects.requireNonNull(requestFingerprint, "requestFingerprint");
  }

  public UUID id() {
    return id;
  }

  public String requestFingerprint() {
    return requestFingerprint;
  }
}
