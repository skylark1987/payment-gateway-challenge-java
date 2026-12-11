package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.enums.IdempotencyState;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.ReplayedFailureException;
import com.checkout.payment.gateway.model.ErrorOutcome;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The only repository: owns every column of the single H2 {@code payments} row, keyed by the payment
 * id generated before the bank call.
 *
 * <p>The payment columns hold the immutable {@link PaymentRecord}: PAN is already AES-GCM
 * ciphertext here and CVV never reaches this layer. The idempotency columns are guarded by the
 * unique constraint on {@code idempotency_key}, which makes the first INSERT the atomic ownership
 * decision. States are {@code PROCESSING -> COMPLETED} on success, {@code PROCESSING -> RETRYABLE
 * -> PROCESSING} on a transient failure, and {@code PROCESSING -> FAILED} on a terminal failure. A
 * RETRYABLE row keeps the payment id so a retry reuses it as the bank idempotency key; a FAILED row
 * keeps the error response so a retry replays it. {@code add} lists only payment columns, so
 * writing a result never clears the reservation on the same row.
 *
 * <p>The fingerprint is never logged: it is derived from the PAN and CVV.
 */
@Repository
public class PaymentsRepository {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentsRepository.class);

  private final JdbcTemplate jdbc;
  private final ObjectMapper objectMapper;

  public PaymentsRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
    this.jdbc = jdbc;
    this.objectMapper = objectMapper;
  }

  /** Inserts or replaces a payment record by id, preserving the previous map's put semantics. */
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

  /** Either an owned attempt with its payment id, or a stored response to replay. */
  public record Attempt(UUID paymentId, PostPaymentResponse replay) {
    public boolean isReplay() {
      return replay != null;
    }
  }

  private record Row(String fingerprint, IdempotencyState idempotencyState, UUID paymentId,
                     String responseJson) {
  }

  /**
   * Reserves the key for this attempt, or resolves what an earlier attempt left behind. A new key
   * and a RETRYABLE key both return ownership; COMPLETED replays, FAILED replays the stored error,
   * PROCESSING and fingerprint mismatches fail fast.
   */
  public Attempt begin(String key, String fingerprint, UUID proposedPaymentId) {
    try {
      jdbc.update("INSERT INTO payments (id, idempotency_key, request_fingerprint, idempotency_state)"
              + " VALUES (?, ?, ?, ?)",
          proposedPaymentId.toString(), key, fingerprint, IdempotencyState.PROCESSING.name());
      LOG.info("payment.idempotency.reserved key={} idempotency_state=PROCESSING", key);
      return new Attempt(proposedPaymentId, null);
    } catch (DuplicateKeyException ex) {
      return resumeOrReplay(key, fingerprint);
    }
  }

  private Attempt resumeOrReplay(String key, String fingerprint) {
    Row row = load(key);
    // A different body is a caller error in every state, including PROCESSING and RETRYABLE.
    if (!row.fingerprint().equals(fingerprint)) {
      LOG.warn("payment.idempotency.conflict key={} idempotency_state={}", key, row.idempotencyState());
      throw new IdempotencyConflictException();
    }

    if (row.idempotencyState() == IdempotencyState.COMPLETED) {
      LOG.info("payment.idempotency.replay key={} id={} idempotency_state=COMPLETED", key, row.paymentId());
      return new Attempt(row.paymentId(), readResponse(row.responseJson()));
    }
    if (row.idempotencyState() == IdempotencyState.FAILED) {
      LOG.info("payment.idempotency.replay key={} idempotency_state=FAILED", key);
      throw new ReplayedFailureException(readFailure(row.responseJson()));
    }
    if (row.idempotencyState() == IdempotencyState.RETRYABLE) {
      // Conditional update: if two clients retry at once, only one takes ownership of the row.
      int updated = jdbc.update("UPDATE payments SET idempotency_state = ?"
              + " WHERE idempotency_key = ? AND idempotency_state = ?",
          IdempotencyState.PROCESSING.name(), key, IdempotencyState.RETRYABLE.name());
      if (updated != 1) {
        LOG.warn("payment.idempotency.in_progress key={} idempotency_state=RETRYABLE", key);
        throw new IdempotencyInProgressException();
      }
      LOG.info("payment.idempotency.retry key={} id={} idempotency_state=PROCESSING", key, row.paymentId());
      return new Attempt(row.paymentId(), null);
    }
    LOG.warn("payment.idempotency.in_progress key={} idempotency_state=PROCESSING", key);
    throw new IdempotencyInProgressException();
  }

  private Row load(String key) {
    List<Row> rows = jdbc.query(
        "SELECT request_fingerprint, idempotency_state, id, response_json FROM payments"
            + " WHERE idempotency_key = ?",
        (rs, index) -> new Row(rs.getString("request_fingerprint"),
            IdempotencyState.valueOf(rs.getString("idempotency_state")),
            UUID.fromString(rs.getString("id")),
            rs.getString("response_json")),
        key);
    if (rows.isEmpty()) {
      // The key is no longer bound to an attempt; treat it as a fresh retry.
      throw new IdempotencyInProgressException();
    }
    return rows.get(0);
  }

  public void complete(String key, PostPaymentResponse response) {
    String json = writeResponse(response);
    jdbc.update("UPDATE payments SET idempotency_state = ?, response_json = ?"
            + " WHERE idempotency_key = ? AND idempotency_state = ?",
        IdempotencyState.COMPLETED.name(), json, key, IdempotencyState.PROCESSING.name());
    LOG.info("payment.idempotency.completed key={} id={} idempotency_state=COMPLETED", key, response.getId());
  }

  /** Keeps the payment id so a client retry sends the same key to the bank. */
  public void markRetryable(String key) {
    jdbc.update("UPDATE payments SET idempotency_state = ?"
            + " WHERE idempotency_key = ? AND idempotency_state = ?",
        IdempotencyState.RETRYABLE.name(), key, IdempotencyState.PROCESSING.name());
    LOG.info("payment.idempotency.retryable key={} idempotency_state=RETRYABLE", key);
  }

  /** Stores the error response of a terminal failure so a retry can replay it verbatim. */
  public void fail(String key, ErrorOutcome failure) {
    jdbc.update("UPDATE payments SET idempotency_state = ?, response_json = ?"
            + " WHERE idempotency_key = ? AND idempotency_state = ?",
        IdempotencyState.FAILED.name(), writeFailure(failure), key,
        IdempotencyState.PROCESSING.name());
    LOG.info("payment.idempotency.failed key={} idempotency_state=FAILED error={}", key, failure.errorCode());
  }

  private String writeResponse(PostPaymentResponse response) {
    try {
      return objectMapper.writeValueAsString(response);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Could not store idempotent response", ex);
    }
  }

  private PostPaymentResponse readResponse(String json) {
    try {
      return objectMapper.readValue(json, PostPaymentResponse.class);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Could not restore idempotent response", ex);
    }
  }

  private String writeFailure(ErrorOutcome failure) {
    try {
      return objectMapper.writeValueAsString(failure);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Could not store idempotent failure", ex);
    }
  }

  private ErrorOutcome readFailure(String json) {
    try {
      return objectMapper.readValue(json, ErrorOutcome.class);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Could not restore idempotent failure", ex);
    }
  }
}
