package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.model.PaymentRecord;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/**
 * In-memory payment storage, as allowed by the challenge.
 *
 * <p>A {@link ConcurrentHashMap} keyed by immutable payment id makes concurrent reads and writes
 * safe without locking the whole repository. Swapping this for a database is a drop-in change at
 * the service boundary; note that idempotency state lives in a separate repository and would move
 * to the same database if the gateway ever ran on more than one instance.
 */
@Repository
public class PaymentsRepository {

  private final ConcurrentHashMap<UUID, PaymentRecord> payments = new ConcurrentHashMap<>();

  public void add(PaymentRecord payment) {
    payments.put(payment.id(), payment);
  }

  public Optional<PaymentRecord> get(UUID id) {
    return Optional.ofNullable(payments.get(id));
  }
}
