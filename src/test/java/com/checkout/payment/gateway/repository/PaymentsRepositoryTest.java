package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.repository.PaymentsRepository.Attempt;
import com.checkout.payment.gateway.repository.PaymentsRepository.RequestSnapshot;
import com.checkout.payment.gateway.repository.PaymentsRepository.RetryCandidate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/** Verifies payment storage and the idempotency state machine against real H2. */
class PaymentsRepositoryTest {

  private EmbeddedDatabase database;
  private PaymentsRepository repository;

  @BeforeEach
  void setUp() {
    database = new EmbeddedDatabaseBuilder()
        .setType(EmbeddedDatabaseType.H2)
        .generateUniqueName(true)
        .addScript("classpath:schema.sql")
        .build();
    repository = new PaymentsRepository(new JdbcTemplate(database));
  }

  @AfterEach
  void tearDown() {
    database.shutdown();
  }

  @Test
  void storesAndReadsInternalPaymentFields() {
    Attempt attempt = repository.begin("stored-key", "fingerprint",
        snapshot("ciphertext-not-the-pan", 4, 2030, "GBP", 1050));
    UUID id = attempt.paymentId();
    repository.complete("stored-key",
        record(id, PaymentStatus.DECLINED, 4, 2030, "GBP", 1050));

    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.id()).isEqualTo(id);
      assertThat(stored.status()).isEqualTo(PaymentStatus.DECLINED);
      assertThat(stored.cardNumberLastFour()).isEqualTo(8877);
      assertThat(stored.expiryMonth()).isEqualTo(4);
      assertThat(stored.expiryYear()).isEqualTo(2030);
      assertThat(stored.currency()).isEqualTo("GBP");
      assertThat(stored.amount()).isEqualTo(1050);
      // The authorization code is part of the record and persisted in the row, but never public.
      assertThat(stored.authorizationCode()).isEqualTo("auth-code");
    });
    assertThat(jdbc().queryForObject(
        "SELECT encrypted_card_number FROM payments WHERE id = ?", String.class, id.toString()))
        .isEqualTo("ciphertext-not-the-pan");
    assertThat(jdbc().queryForObject(
        "SELECT authorization_code FROM payments WHERE id = ?", String.class, id.toString()))
        .isEqualTo("auth-code");
  }

  @Test
  void pendingIdIsReadableBeforeComplete() {
    Attempt attempt = repository.begin("complete-key", "fingerprint", snapshot());
    UUID id = attempt.paymentId();
    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.status()).isEqualTo(PaymentStatus.PENDING);
      assertThat(stored.cardNumberLastFour()).isEqualTo(8877);
    });

    repository.complete("complete-key", record(id));
    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.status()).isEqualTo(PaymentStatus.AUTHORIZED);
      assertThat(stored.amount()).isEqualTo(100);
      assertThat(stored.currency()).isEqualTo("GBP");
    });
  }

  @Test
  void completedKeyReplaysTheStoredRecordInsteadOfAResponseBody() {
    Attempt first = repository.begin("key", "fingerprint", snapshot());
    UUID id = first.paymentId();
    assertThat(first.isReplay()).isFalse();

    repository.complete("key", record(id));

    Attempt replay = repository.begin("key", "fingerprint", snapshot());
    assertThat(replay.isReplay()).isTrue();
    assertThat(replay.paymentId()).isEqualTo(id);
    assertThat(replay.errorCode()).isNull();
    assertThat(replay.record()).isNotNull();
    assertThat(replay.record().id()).isEqualTo(id);
    assertThat(replay.record().status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(replay.record().amount()).isEqualTo(100);
  }

  @Test
  void retryableKeyIsRejectedForClientsAndClaimedOnlyByTheWorker() {
    Attempt first = repository.begin("key", "fingerprint", snapshot());
    assertThat(first.isReplay()).isFalse();

    repository.markRetryable("key");

    // A client retry never claims the row: it gets 409 and the worker owns the retry.
    assertThatThrownBy(() -> repository.begin("key", "fingerprint", snapshot()))
        .isInstanceOf(IdempotencyInProgressException.class);
    List<RetryCandidate> claimed = repository.claimRetryable(Instant.now().plusSeconds(1));
    assertThat(claimed).hasSize(1);
    assertThat(claimed.get(0).paymentId()).isEqualTo(first.paymentId());
  }

  @Test
  void inProgressKeyIsRejectedAndADifferentBodyAlwaysConflicts() {
    repository.begin("key", "fingerprint", snapshot());

    assertThatThrownBy(() -> repository.begin("key", "fingerprint", snapshot()))
        .isInstanceOf(IdempotencyInProgressException.class);
    assertThatThrownBy(() -> repository.begin("key", "another-fingerprint", snapshot()))
        .isInstanceOf(IdempotencyConflictException.class);
  }

  @Test
  void onlyOneConcurrentWorkerClaimTakesOwnershipOfARetryableKey() throws Exception {
    repository.begin("key", "fingerprint", snapshot());
    repository.markRetryable("key");

    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch go = new CountDownLatch(1);
    AtomicInteger owners = new AtomicInteger();
    try {
      Future<?> first = pool.submit(() -> claim(ready, go, owners));
      Future<?> second = pool.submit(() -> claim(ready, go, owners));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      go.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
    } finally {
      go.countDown();
      pool.shutdownNow();
    }
    assertThat(owners.get()).isEqualTo(1);
  }

  private Void claim(CountDownLatch ready, CountDownLatch go, AtomicInteger owners)
      throws InterruptedException {
    ready.countDown();
    go.await(5, TimeUnit.SECONDS);
    if (!repository.claimRetryable(Instant.now().plusSeconds(1)).isEmpty()) {
      owners.incrementAndGet();
    }
    return null;
  }

  @Test
  void paymentOutcomeAndIdempotencyStateShareTheSameRow() {
    Attempt first = repository.begin("key", "fingerprint", snapshot());
    UUID id = first.paymentId();
    // A reservation is a known payment with a Pending public status until the bank answers.
    assertThat(repository.get(id)).hasValueSatisfying(stored ->
        assertThat(stored.status()).isEqualTo(PaymentStatus.PENDING));

    // The reservation stays intact while the bank call is in flight.
    assertThatThrownBy(() -> repository.begin("key", "fingerprint", snapshot()))
        .isInstanceOf(IdempotencyInProgressException.class);
    assertThatThrownBy(() -> repository.begin("key", "another-fingerprint", snapshot()))
        .isInstanceOf(IdempotencyConflictException.class);

    repository.complete("key", record(id));
    Attempt replay = repository.begin("key", "fingerprint", snapshot());
    assertThat(replay.record().id()).isEqualTo(id);
    assertThat(repository.get(id)).isPresent();
  }

  @Test
  void failedKeyReplaysOnlyTheStoredErrorCode() {
    Attempt first = repository.begin("key", "fingerprint", snapshot());
    UUID id = first.paymentId();
    repository.fail("key", ErrorCode.BANK_REQUEST_INVALID);

    Attempt replay = repository.begin("key", "fingerprint", snapshot());
    assertThat(replay.isReplay()).isTrue();
    assertThat(replay.record()).isNull();
    assertThat(replay.errorCode()).isEqualTo(ErrorCode.BANK_REQUEST_INVALID);
    assertThat(jdbc().queryForObject(
        "SELECT error_code FROM payments WHERE id = ?", String.class, id.toString()))
        .isEqualTo("BANK_REQUEST_INVALID");
    // A terminal failure is still a known payment, projected as Rejected.
    assertThat(repository.get(id)).hasValueSatisfying(stored ->
        assertThat(stored.status()).isEqualTo(PaymentStatus.REJECTED));
  }

  @Test
  void claimRetryableReturnsTheEncryptedSnapshotAndMovesTheRowToProcessing() {
    Attempt first = repository.begin("key", "fingerprint",
        new RequestSnapshot("pan-cipher", "cvv-cipher", 8877, 4, 2030, "GBP", 1050));
    repository.markRetryable("key");

    List<RetryCandidate> claimed = repository.claimRetryable(Instant.now().plusSeconds(1));

    assertThat(claimed).hasSize(1);
    assertThat(claimed.get(0).key()).isEqualTo("key");
    assertThat(claimed.get(0).paymentId()).isEqualTo(first.paymentId());
    assertThat(claimed.get(0).snapshot().encryptedCardNumber()).isEqualTo("pan-cipher");
    assertThat(claimed.get(0).snapshot().encryptedCvv()).isEqualTo("cvv-cipher");
    assertThat(claimed.get(0).snapshot().cardNumberLastFour()).isEqualTo(8877);
    assertThat(claimed.get(0).snapshot().amount()).isEqualTo(1050);
    assertThat(claimed.get(0).retryCount()).isEqualTo(1);
    // Claimed once: the row is PROCESSING now, so a second pass sees nothing.
    assertThat(repository.claimRetryable()).isEmpty();
  }

  @Test
  void claimRetryableSkipsRowsThatAreNotRetryable() {
    Attempt completed = repository.begin("completed", "fingerprint", snapshot());
    repository.complete("completed", record(completed.paymentId()));
    repository.begin("processing", "fingerprint", snapshot());

    assertThat(repository.claimRetryable()).isEmpty();
  }

  @Test
  void claimRetryableSkipsRowsUntilTheirPersistedNextRetryAt() {
    repository.begin("key", "fingerprint", snapshot());
    repository.markRetryable("key", 60_000);
    Instant now = Instant.now();

    assertThat(repository.claimRetryable(now)).isEmpty();
    assertThat(repository.claimRetryable(now.plusSeconds(61))).hasSize(1);
  }

  private JdbcTemplate jdbc() {
    return new JdbcTemplate(database);
  }

  private RequestSnapshot snapshot() {
    return snapshot("cipher-pan", 4, 2030, "GBP", 100);
  }

  private RequestSnapshot snapshot(String encryptedPan, int month, int year, String currency,
      int amount) {
    return new RequestSnapshot(encryptedPan, "cipher-cvv", 8877, month, year, currency, amount);
  }

  private PaymentRecord record(UUID id) {
    return record(id, PaymentStatus.AUTHORIZED, 4, 2030, "GBP", 100);
  }

  private PaymentRecord record(UUID id, PaymentStatus status, int month, int year, String currency,
      int amount) {
    return new PaymentRecord(id, status, "auth-code", 8877, month, year, currency, amount);
  }
}
