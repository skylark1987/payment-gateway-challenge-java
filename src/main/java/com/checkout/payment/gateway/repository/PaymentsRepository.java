package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.PaymentRecord;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Owns the payment columns of the single H2 {@code payments} row, keyed by the payment id generated
 * before the bank call.
 *
 * <p>The same row also carries the idempotency state managed by {@link IdempotencyRepository};
 * {@code MERGE} lists only payment columns so a retryable attempt keeps its state and fingerprint.
 * The PAN is already AES-GCM ciphertext in {@link PaymentRecord} and is stored as-is, while CVV
 * never reaches this layer. Status uses the same wire name as the public API.
 */
@Repository
public class PaymentsRepository {

  private final JdbcTemplate jdbc;

  public PaymentsRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Inserts or replaces a record by id, preserving the previous map's put semantics. */
  public void add(PaymentRecord payment) {
    jdbc.update("""
        MERGE INTO payments (id, payment_status, authorization_code, card_number_last_four,
            encrypted_card_number, expiry_month, expiry_year, currency, amount)
        KEY (id)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        payment.id().toString(),
        payment.status().getName(),
        payment.authorizationCode(),
        payment.cardNumberLastFour(),
        payment.encryptedCardNumber(),
        payment.expiryMonth(),
        payment.expiryYear(),
        payment.currency(),
        payment.amount());
  }

  public Optional<PaymentRecord> get(UUID id) {
    List<PaymentRecord> records = jdbc.query("""
        SELECT id, payment_status, authorization_code, card_number_last_four, encrypted_card_number,
               expiry_month, expiry_year, currency, amount
        FROM payments WHERE id = ? AND payment_status IS NOT NULL
        """, (rs, rowNum) -> new PaymentRecord(
        UUID.fromString(rs.getString("id")),
        PaymentStatus.fromName(rs.getString("payment_status")),
        rs.getString("authorization_code"),
        rs.getInt("card_number_last_four"),
        rs.getString("encrypted_card_number"),
        rs.getInt("expiry_month"),
        rs.getInt("expiry_year"),
        rs.getString("currency"),
        rs.getInt("amount")), id.toString());
    return records.stream().findFirst();
  }
}
