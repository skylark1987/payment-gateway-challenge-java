package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * Stores the lifecycle of an Idempotency-Key: PROCESSING (reserved, no response yet) followed by
 * COMPLETED. {@code putIfAbsent} makes exactly one caller the owner of a key, before any bank call
 * happens, so a concurrent retry can never start a second authorization.
 *
 * <p>Every branch logs the key so one attempt can be followed with a single grep. The request
 * fingerprint is deliberately not logged: it is derived from the PAN and CVV, and a log line is
 * not a safe place for either.
 */
@Repository
public class IdempotencyRepository {

  private static final Logger LOG = LoggerFactory.getLogger(IdempotencyRepository.class);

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
    // One atomic operation decides ownership. A containsKey-then-put check would let two threads
    // both believe they own the key and call the bank twice.
    Reservation previous = reservations.putIfAbsent(key, new Reservation(fingerprint, null));
    if (previous == null) {
      LOG.info("payment.idempotency.reserved key={} state=PROCESSING", key);
      return Optional.empty();
    }
    // Fingerprint is checked first: a reused key with a different body is a caller error in every
    // state, including PROCESSING, so it must not be reported as a transient in-progress retry.
    if (!previous.fingerprint().equals(fingerprint)) {
      LOG.warn("payment.idempotency.conflict key={} state={}",
          key, previous.completed() ? "COMPLETED" : "PROCESSING");
      throw new IdempotencyConflictException();
    }
    if (!previous.completed()) {
      LOG.warn("payment.idempotency.in_progress key={} state=PROCESSING", key);
      throw new IdempotencyInProgressException();
    }
    LOG.info("payment.idempotency.replay key={} id={} state=COMPLETED",
        key, previous.response().getId());
    return Optional.of(previous.response());
  }

  public void complete(String key, PostPaymentResponse response) {
    // computeIfPresent, not put: never create a reservation that was never reserved here.
    reservations.computeIfPresent(key,
        (id, reservation) -> new Reservation(reservation.fingerprint(), response));
    LOG.info("payment.idempotency.completed key={} id={} state=COMPLETED", key, response.getId());
  }

  /** Frees the key after a failed attempt so the client can retry with the same key. */
  public void release(String key) {
    reservations.remove(key);
    LOG.info("payment.idempotency.released key={} state=NONE", key);
  }
}
