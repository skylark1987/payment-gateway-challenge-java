package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.IdempotencyState;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.model.PaymentRecord;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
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
 * <p>The repository stores state, not public responses. Every row carries a public
 * {@link PaymentStatus}: PENDING at reservation, AUTHORIZED/DECLINED on success, and REJECTED on a
 * terminal failure, whose {@link ErrorCode} is also stored for replay. A replay is reconstructed
 * from those columns: a COMPLETED row becomes a {@link PaymentRecord} that the service maps to a
 * response, and a FAILED row yields its error code for the service to translate into the right
 * error response. No DTO or JSON is persisted, so changing the public contract never requires
 * migrating stored data.
 *
 * <p>PAN/CVV and the other request fields are written once by {@link #begin} as an encrypted
 * {@link RequestSnapshot} and are never rewritten after the bank call. The idempotency columns are
 * guarded by the unique constraint on {@code idempotency_key}, which makes the first INSERT the
 * atomic ownership decision. States are {@code PROCESSING -> COMPLETED} on success,
 * {@code PROCESSING -> RETRYABLE -> PROCESSING} on a transient failure, and
 * {@code PROCESSING -> FAILED} on a terminal failure. The background worker is the only actor that
 * claims a RETRYABLE row; a client retry of an in-flight or retryable key gets 409, so there is no
 * client/worker race. A RETRYABLE row keeps the payment id so the worker reuses it as the bank
 * idempotency key. Each claim increments {@code retry_count}; the following transient failure
 * persists {@code next_retry_at}, so the per-record delay survives a restart and an exhausted row
 * becomes {@code FAILED} with {@code RETRY_EXHAUSTED}.
 *
 * <p>The fingerprint is never logged: it is derived from the PAN and CVV. Every row has a
 * mandatory, unique client key. A reserved row also stores an encrypted {@link RequestSnapshot} of
 * everything needed to rebuild the bank request, so a background retry never depends on the
 * original client still being connected. CVV is encrypted (AES-GCM) like the PAN; this is a
 * deliberate trade for autonomous retries, while the public response and logs still never expose
 * it.
 */
@Repository
public class PaymentsRepository {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentsRepository.class);

  private final JdbcTemplate jdbc;

  public PaymentsRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns the payment record for any existing id, including pending and failed rows. */
  public Optional<PaymentRecord> get(UUID id) {
    List<PaymentRecord> records = jdbc.query("""
        SELECT id, payment_status, authorization_code, card_number_last_four,
               expiry_month, expiry_year, currency, amount
        FROM payments WHERE id = ?
        """, (rs, rowNum) -> new PaymentRecord(
        UUID.fromString(rs.getString("id")),
        PaymentStatus.fromName(rs.getString("payment_status")),
        rs.getString("authorization_code"),
        rs.getInt("card_number_last_four"),
        rs.getInt("expiry_month"),
        rs.getInt("expiry_year"),
        rs.getString("currency"),
        rs.getInt("amount")), id.toString());
    return records.stream().findFirst();
  }

  /**
   * Either an owned, brand-new attempt, or the terminal state of a previous attempt: exactly one of
   * {@code record} (COMPLETED) and {@code errorCode} (FAILED) is present on a replay.
   */
  public record Attempt(UUID paymentId, PaymentRecord record, ErrorCode errorCode) {
    public boolean isReplay() {
      return record != null || errorCode != null;
    }
  }

  /** Request snapshot stored at reservation so a background retry can rebuild it. */
  public record RequestSnapshot(String encryptedCardNumber, String encryptedCvv,
                                int cardNumberLastFour, int expiryMonth, int expiryYear,
                                String currency, int amount) {
  }

  /** A RETRYABLE row claimed by a background worker, carrying what it needs to re-authorize. */
  public record RetryCandidate(String key, UUID paymentId, RequestSnapshot snapshot, int retryCount) {
  }

  private record Row(String fingerprint, IdempotencyState idempotencyState, UUID paymentId,
                     String errorCode) {
  }

  /**
   * Reserves the key, generates the payment id that owns the row and persists the encrypted request
   * snapshot in the same row. Storing the snapshot at reservation time (before the bank call) is
   * what lets a background worker retry a lost/timeout attempt without the original client being
   * present. Returning the generated id keeps the bank idempotency key owned by the repository.
   */
  public Attempt begin(String key, String fingerprint, RequestSnapshot snapshot) {
    UUID paymentId = UUID.randomUUID();
    try {
      jdbc.update("""
              INSERT INTO payments (id, idempotency_key, request_fingerprint, idempotency_state,
                  payment_status, card_number_last_four, encrypted_card_number, encrypted_cvv,
                  expiry_month, expiry_year, currency, amount)
              VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
              """,
          paymentId.toString(), key, fingerprint, IdempotencyState.PROCESSING.name(),
          PaymentStatus.PENDING.getName(), snapshot.cardNumberLastFour(),
          snapshot.encryptedCardNumber(), snapshot.encryptedCvv(), snapshot.expiryMonth(),
          snapshot.expiryYear(), snapshot.currency(), snapshot.amount());
      LOG.info("payment.idempotency.reserved key={} idempotency_state=PROCESSING", key);
      return new Attempt(paymentId, null, null);
    } catch (DuplicateKeyException ex) {
      return replay(key, fingerprint);
    }
  }

  /** Claims rows whose per-record delay has elapsed, using the current time. */
  public List<RetryCandidate> claimRetryable() {
    return claimRetryable(Instant.now());
  }

  /**
   * Finds RETRYABLE rows due at {@code now} and atomically claims each one by moving it back to
   * PROCESSING. The claim also increments {@code retry_count}, so the count records real worker
   * attempts even if the process dies before writing the outcome. The conditional UPDATE means only
   * one worker wins a given row; others see zero rows updated and skip it.
   */
  public List<RetryCandidate> claimRetryable(Instant now) {
    Timestamp nowTs = Timestamp.from(now);
    List<RetryCandidate> claimed = new ArrayList<>();
    List<RetryCandidate> candidates = jdbc.query("""
            SELECT idempotency_key, id, encrypted_card_number, encrypted_cvv,
                   card_number_last_four, expiry_month, expiry_year, currency, amount, retry_count
            FROM payments
            WHERE idempotency_state = ? AND (next_retry_at IS NULL OR next_retry_at <= ?)
            """, (rs, index) -> new RetryCandidate(
            rs.getString("idempotency_key"),
            UUID.fromString(rs.getString("id")),
            new RequestSnapshot(
                rs.getString("encrypted_card_number"),
                rs.getString("encrypted_cvv"),
                rs.getInt("card_number_last_four"),
                rs.getInt("expiry_month"),
                rs.getInt("expiry_year"),
                rs.getString("currency"),
                rs.getInt("amount")),
            rs.getInt("retry_count") + 1),
        IdempotencyState.RETRYABLE.name(), nowTs);
    for (RetryCandidate candidate : candidates) {
      if (claim(candidate.key(), nowTs)) {
        LOG.info("payment.idempotency.retry_claimed key={} id={} retry_count={} "
                + "idempotency_state=PROCESSING",
            candidate.key(), candidate.paymentId(), candidate.retryCount());
        claimed.add(candidate);
      }
    }
    return claimed;
  }

  /** The single atomic ownership move: RETRYABLE -> PROCESSING, plus one counted attempt. */
  private boolean claim(String key, Timestamp now) {
    int updated = jdbc.update("""
            UPDATE payments SET idempotency_state = ?, retry_count = retry_count + 1
            WHERE idempotency_key = ? AND idempotency_state = ?
              AND (next_retry_at IS NULL OR next_retry_at <= ?)
            """,
        IdempotencyState.PROCESSING.name(), key, IdempotencyState.RETRYABLE.name(), now);
    return updated == 1;
  }

  /**
   * Resolves a duplicate key by returning the terminal result stored in the row. There is no resume
   * here: the client never owns a retry, so PROCESSING/RETRYABLE simply yield 409 and the worker
   * takes those rows. Turning that state into an HTTP response is the service's job.
   */
  private Attempt replay(String key, String fingerprint) {
    Row row = load(key);
    // A different body is a caller error in every state, including PROCESSING and RETRYABLE.
    if (!row.fingerprint().equals(fingerprint)) {
      LOG.warn("payment.idempotency.conflict key={} idempotency_state={}", key, row.idempotencyState());
      throw new IdempotencyConflictException();
    }

    if (row.idempotencyState() == IdempotencyState.COMPLETED) {
      LOG.info("payment.idempotency.replay key={} id={} idempotency_state=COMPLETED", key, row.paymentId());
      PaymentRecord record = get(row.paymentId())
          .orElseThrow(() -> new IllegalStateException("Completed row has no payment record: " + key));
      return new Attempt(row.paymentId(), record, null);
    }
    if (row.idempotencyState() == IdempotencyState.FAILED) {
      LOG.info("payment.idempotency.replay key={} idempotency_state=FAILED", key);
      return new Attempt(row.paymentId(), null, ErrorCode.valueOf(row.errorCode()));
    }
    // RETRYABLE is not a client-owned state: the background worker is the only actor that claims
    // it. A client retrying an in-flight or retryable key simply gets 409 and comes back later;
    // there is no client/worker race because the client never touches the row's state here.
    LOG.warn("payment.idempotency.in_progress key={} idempotency_state={}", key,
        row.idempotencyState());
    throw new IdempotencyInProgressException();
  }

  private Row load(String key) {
    List<Row> rows = jdbc.query(
        "SELECT request_fingerprint, idempotency_state, id, error_code FROM payments"
            + " WHERE idempotency_key = ?",
        (rs, index) -> new Row(rs.getString("request_fingerprint"),
            IdempotencyState.valueOf(rs.getString("idempotency_state")),
            UUID.fromString(rs.getString("id")),
            rs.getString("error_code")),
        key);
    if (rows.isEmpty()) {
      // The key is no longer bound to an attempt; treat it as a fresh retry.
      throw new IdempotencyInProgressException();
    }
    return rows.get(0);
  }

  /**
   * Writes the bank outcome in one conditional update. The authorization code comes from the
   * {@link PaymentRecord} itself; no response DTO is stored, so the response is rebuilt from this
   * row on replay.
   */
  public void complete(String key, PaymentRecord payment) {
    int updated = jdbc.update("""
            UPDATE payments
            SET idempotency_state = ?, payment_status = ?, authorization_code = ?,
                card_number_last_four = ?, next_retry_at = NULL
            WHERE idempotency_key = ? AND idempotency_state = ?
            """,
        IdempotencyState.COMPLETED.name(), payment.status().getName(), payment.authorizationCode(),
        payment.cardNumberLastFour(), key, IdempotencyState.PROCESSING.name());
    if (updated != 1) {
      LOG.warn("payment.idempotency.complete_skipped key={} expected=PROCESSING updated={}", key,
          updated);
      return;
    }
    LOG.info("payment.idempotency.completed key={} id={} idempotency_state=COMPLETED", key,
        payment.id());
  }

  /** Marks a row immediately due; kept for callers that do not compute a per-record delay. */
  public void markRetryable(String key) {
    markRetryable(key, 0);
  }

  /**
   * Keeps the payment id so the worker retry sends the same key to the bank, and stores when that
   * retry becomes due. The delay is persisted rather than kept in memory, so a restart does not
   * change an individual payment's schedule.
   */
  public void markRetryable(String key, long delayMs) {
    Timestamp nextRetryAt = Timestamp.from(Instant.now().plusMillis(Math.max(0, delayMs)));
    int updated = jdbc.update("""
            UPDATE payments SET idempotency_state = ?, next_retry_at = ?
            WHERE idempotency_key = ? AND idempotency_state = ?
            """,
        IdempotencyState.RETRYABLE.name(), nextRetryAt, key,
        IdempotencyState.PROCESSING.name());
    if (updated != 1) {
      LOG.warn("payment.idempotency.retryable_skipped key={} expected=PROCESSING updated={}", key,
          updated);
      return;
    }
    LOG.info("payment.idempotency.retryable key={} next_retry_at={} idempotency_state=RETRYABLE",
        key, nextRetryAt);
  }

  /** Stores the terminal Rejected status and error code; the service maps the code to a response. */
  public void fail(String key, ErrorCode errorCode) {
    int updated = jdbc.update("""
            UPDATE payments SET idempotency_state = ?, payment_status = ?, error_code = ?,
                next_retry_at = NULL
            WHERE idempotency_key = ? AND idempotency_state = ?
            """,
        IdempotencyState.FAILED.name(), PaymentStatus.REJECTED.getName(), errorCode.name(), key,
        IdempotencyState.PROCESSING.name());
    if (updated != 1) {
      LOG.warn("payment.idempotency.fail_skipped key={} expected=PROCESSING updated={}", key,
          updated);
      return;
    }
    LOG.info("payment.idempotency.failed key={} idempotency_state=FAILED error={}", key, errorCode);
  }
}
