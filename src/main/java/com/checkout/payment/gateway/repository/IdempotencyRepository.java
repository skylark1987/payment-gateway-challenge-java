package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/**
 * Stores the lifecycle of an Idempotency-Key: PROCESSING (reserved, no response yet) followed by
 * COMPLETED. {@code putIfAbsent} makes exactly one caller the owner of a key, before any bank call
 * happens, so a concurrent retry can never start a second authorization.
 */
@Repository
public class IdempotencyRepository {

  private record Reservation(String fingerprint, PostPaymentResponse response) {
    boolean completed() {
      return response != null;
    }
  }

  private final ConcurrentHashMap<String, Reservation> reservations = new ConcurrentHashMap<>();

  /**
   * Returns the stored response when the key is COMPLETED, or empty when this call owns the new
   * reservation. A different body or an unfinished earlier attempt is rejected immediately.
   */
  public Optional<PostPaymentResponse> reserveOrGet(String key, String fingerprint) {
    Reservation previous = reservations.putIfAbsent(key, new Reservation(fingerprint, null));
    if (previous == null) {
      return Optional.empty();
    }
    if (!previous.fingerprint().equals(fingerprint)) {
      throw new IdempotencyConflictException();
    }
    if (!previous.completed()) {
      throw new IdempotencyInProgressException();
    }
    return Optional.of(previous.response());
  }

  public void complete(String key, PostPaymentResponse response) {
    reservations.computeIfPresent(key,
        (id, reservation) -> new Reservation(reservation.fingerprint(), response));
  }

  /** Frees the key after a failed attempt so the client can retry with the same key. */
  public void release(String key) {
    reservations.remove(key);
  }
}
