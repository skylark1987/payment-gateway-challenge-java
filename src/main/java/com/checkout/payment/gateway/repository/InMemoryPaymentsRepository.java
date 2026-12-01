package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.model.PaymentRecord;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/** In-memory test double for payment record storage, as allowed by the challenge. */
@Repository
public class InMemoryPaymentsRepository implements PaymentsRepository {

  private final ConcurrentHashMap<UUID, PaymentRecord> payments = new ConcurrentHashMap<>();

  @Override
  public void add(PaymentRecord payment) {
    payments.put(payment.id(), payment);
  }

  @Override
  public Optional<PaymentRecord> get(UUID id) {
    return Optional.ofNullable(payments.get(id));
  }
}
