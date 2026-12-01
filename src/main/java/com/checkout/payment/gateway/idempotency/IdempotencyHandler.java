package com.checkout.payment.gateway.idempotency;

import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.InvalidIdempotencyKeyException;
import com.checkout.payment.gateway.model.IdempotencySlot;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.util.IdGenerator;
import com.checkout.payment.gateway.util.RequestFingerprint;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Owns idempotency end to end: key validation, reserve-before-work, replay, conflict detection and
 * completion. The key and a freshly allocated payment id are stored before {@code action} runs, so
 * a concurrent caller is told the key is still in progress instead of triggering a second bank call.
 * The action produces an internal {@link PaymentRecord}; public DTO mapping stays in the service.
 */
@Component
public class IdempotencyHandler {

  private static final Logger LOG = LoggerFactory.getLogger(IdempotencyHandler.class);
  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._~-]{1,255}");

  private final PaymentsRepository repository;
  private final IdGenerator idGenerator;
  private final ConcurrentHashMap<String, IdempotencySlot> reservations =
      new ConcurrentHashMap<>();

  public IdempotencyHandler(PaymentsRepository repository, IdGenerator idGenerator) {
    this.repository = repository;
    this.idGenerator = idGenerator;
  }

  public String normalizeKey(String key) {
    if (key == null) {
      return null;
    }
    String normalized = key.trim();
    if (!IDEMPOTENCY_KEY.matcher(normalized).matches()) {
      throw new InvalidIdempotencyKeyException();
    }
    return normalized;
  }

  /**
   * Runs {@code action} at most once per key. The id passed to the action is allocated before the
   * key is reserved, so the winner builds its record with the same id the reservation carries.
   * Losers look the id up in the repository: a stored record is replayed, a missing one means the
   * winner is still working.
   */
  public PaymentRecord execute(String key, PostPaymentRequest request,
      Function<UUID, PaymentRecord> action) {
    UUID id = idGenerator.generate();
    if (key == null) {
      PaymentRecord record = action.apply(id);
      repository.add(record);
      return record;
    }

    IdempotencySlot slot = new IdempotencySlot(id, RequestFingerprint.of(request));
    IdempotencySlot existing = reservations.putIfAbsent(key, slot);
    if (existing == null) {
      return runAsWinner(key, slot, action);
    }
    return replayOrInProgress(key, existing, request);
  }

  private PaymentRecord runAsWinner(
      String key, IdempotencySlot slot, Function<UUID, PaymentRecord> action) {
    try {
      PaymentRecord record = action.apply(slot.id());
      repository.add(record);
      LOG.info("idempotency.completed key={} id={}", key, record.id());
      return record;
    } catch (RuntimeException ex) {
      // Release the key so a retry can start fresh; a caller that got 409 simply tries again.
      reservations.remove(key, slot);
      throw ex;
    }
  }

  private PaymentRecord replayOrInProgress(
      String key, IdempotencySlot slot, PostPaymentRequest request) {
    if (!slot.requestFingerprint().equals(RequestFingerprint.of(request))) {
      LOG.warn("idempotency.conflict key={}", key);
      throw new IdempotencyConflictException();
    }
    Optional<PaymentRecord> record = repository.get(slot.id());
    if (record.isEmpty()) {
      LOG.info("idempotency.inProgress key={} id={}", key, slot.id());
      throw new IdempotencyInProgressException(slot.id());
    }
    LOG.info("idempotency.replay key={} id={}", key, slot.id());
    return record.get();
  }

  /**
   * Whether an id has a reservation that has not been stored yet. Lets GET /payment/{id} report an
   * in-progress 409 while the winner is still talking to the bank instead of a misleading 404; the
   * caller has already established that the repository has no payment for it.
   */
  public boolean isPending(UUID id) {
    return reservations.values().stream().anyMatch(slot -> slot.id().equals(id));
  }
}
