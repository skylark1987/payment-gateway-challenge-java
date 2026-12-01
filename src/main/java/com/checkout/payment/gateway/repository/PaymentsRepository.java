package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.model.PaymentRecord;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for internal payment records, including the bank's authorization code. The
 * gateway is storage-agnostic: today the challenge allows an in-memory test double, tomorrow this
 * can become a JDBC or event-sourced implementation without touching the service layer.
 * Idempotency reservations are a short-lived coordination concern and live in
 * {@code idempotency.IdempotencyHandler}, not here.
 */
public interface PaymentsRepository {

  void add(PaymentRecord payment);

  Optional<PaymentRecord> get(UUID id);
}
