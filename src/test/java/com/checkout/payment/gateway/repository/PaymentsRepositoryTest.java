package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.ReplayedFailureException;
import com.checkout.payment.gateway.model.ErrorOutcome;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository.Attempt;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    repository = new PaymentsRepository(new JdbcTemplate(database), new ObjectMapper());
  }

  @AfterEach
  void tearDown() {
    database.shutdown();
  }

  @Test
  void storesAndReadsEveryField() {
    UUID id = UUID.randomUUID();
    PaymentRecord record = new PaymentRecord(id, PaymentStatus.DECLINED, "",
        8877, "ciphertext-not-the-pan", 4, 2030, "GBP", 1050);

    repository.add(record);

    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.id()).isEqualTo(id);
      assertThat(stored.status()).isEqualTo(PaymentStatus.DECLINED);
      assertThat(stored.authorizationCode()).isEmpty();
      assertThat(stored.cardNumberLastFour()).isEqualTo(8877);
      assertThat(stored.encryptedCardNumber()).isEqualTo("ciphertext-not-the-pan");
      assertThat(stored.expiryMonth()).isEqualTo(4);
      assertThat(stored.expiryYear()).isEqualTo(2030);
      assertThat(stored.currency()).isEqualTo("GBP");
      assertThat(stored.amount()).isEqualTo(1050);
    });
  }

  @Test
  void unknownIdIsEmptyAndReAddingByIdReplacesTheRecord() {
    UUID id = UUID.randomUUID();
    assertThat(repository.get(id)).isEmpty();

    repository.add(record(id, "cipher-1", 100));
    repository.add(record(id, "cipher-2", 200));

    assertThat(repository.get(id)).hasValueSatisfying(stored -> {
      assertThat(stored.encryptedCardNumber()).isEqualTo("cipher-2");
      assertThat(stored.amount()).isEqualTo(200);
    });
  }

  @Test
  void completedKeyReplaysTheStoredResponse() {
    UUID id = UUID.randomUUID();
    Attempt first = repository.begin("key", "fingerprint", id);
    assertThat(first.paymentId()).isEqualTo(id);
    assertThat(first.isReplay()).isFalse();

    repository.complete("key", response(id));

    Attempt replay = repository.begin("key", "fingerprint", UUID.randomUUID());
    assertThat(replay.isReplay()).isTrue();
    assertThat(replay.paymentId()).isEqualTo(id);
    assertThat(replay.replay().getId()).isEqualTo(id);
    assertThat(replay.replay().getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(replay.replay().getAmount()).isEqualTo(100);
  }

  @Test
  void retryableKeyReusesThePaymentIdAfterAFailure() {
    UUID id = UUID.randomUUID();
    Attempt first = repository.begin("key", "fingerprint", id);
    assertThat(first.isReplay()).isFalse();

    repository.markRetryable("key");

    Attempt retry = repository.begin("key", "fingerprint", UUID.randomUUID());
    assertThat(retry.isReplay()).isFalse();
    assertThat(retry.paymentId()).isEqualTo(id);
  }

  @Test
  void inProgressKeyIsRejectedAndADifferentBodyAlwaysConflicts() {
    repository.begin("key", "fingerprint", UUID.randomUUID());

    assertThatThrownBy(() -> repository.begin("key", "fingerprint", UUID.randomUUID()))
        .isInstanceOf(IdempotencyInProgressException.class);
    assertThatThrownBy(() -> repository.begin("key", "another-fingerprint", UUID.randomUUID()))
        .isInstanceOf(IdempotencyConflictException.class);
  }

  @Test
  void onlyOneConcurrentRetryTakesOwnershipOfARetryableKey() throws Exception {
    UUID id = UUID.randomUUID();
    repository.begin("key", "fingerprint", id);
    repository.markRetryable("key");

    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch go = new CountDownLatch(1);
    AtomicInteger owners = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    try {
      Future<?> first = pool.submit(() -> retry(ready, go, owners, rejected));
      Future<?> second = pool.submit(() -> retry(ready, go, owners, rejected));
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      go.countDown();
      first.get(5, TimeUnit.SECONDS);
      second.get(5, TimeUnit.SECONDS);
    } finally {
      go.countDown();
      pool.shutdownNow();
    }
    assertThat(owners.get()).isEqualTo(1);
    assertThat(rejected.get()).isEqualTo(1);
  }

  private Void retry(CountDownLatch ready, CountDownLatch go,
      AtomicInteger owners, AtomicInteger rejected) throws InterruptedException {
    ready.countDown();
    go.await(5, TimeUnit.SECONDS);
    try {
      Attempt attempt = repository.begin("key", "fingerprint", UUID.randomUUID());
      if (!attempt.isReplay()) {
        owners.incrementAndGet();
      }
    } catch (IdempotencyInProgressException ex) {
      rejected.incrementAndGet();
    }
    return null;
  }

  @Test
  void paymentColumnsAndIdempotencyStateShareTheSameRow() {
    UUID id = UUID.randomUUID();
    repository.begin("key", "fingerprint", id);
    // A reservation is only a placeholder until the bank answers: it is not a payment yet.
    assertThat(repository.get(id)).isEmpty();
    repository.add(record(id));

    // Writing payment columns must not clear the reservation or its fingerprint.
    assertThatThrownBy(() -> repository.begin("key", "fingerprint", UUID.randomUUID()))
        .isInstanceOf(IdempotencyInProgressException.class);
    assertThatThrownBy(() -> repository.begin("key", "another-fingerprint", UUID.randomUUID()))
        .isInstanceOf(IdempotencyConflictException.class);

    repository.complete("key", response(id));
    Attempt replay = repository.begin("key", "fingerprint", UUID.randomUUID());
    assertThat(replay.replay().getId()).isEqualTo(id);
    assertThat(repository.get(id)).isPresent();
  }

  @Test
  void failedKeyReplaysTheStoredErrorResponse() {
    UUID id = UUID.randomUUID();
    repository.begin("key", "fingerprint", id);
    repository.fail("key", new ErrorOutcome(400, ErrorCode.BANK_REQUEST_INVALID,
        "Bank rejected the request"));

    Throwable thrown = catchThrowable(
        () -> repository.begin("key", "fingerprint", UUID.randomUUID()));
    assertThat(thrown).isInstanceOf(ReplayedFailureException.class);
    ErrorOutcome replayed = ((ReplayedFailureException) thrown).failure();
    assertThat(replayed.status()).isEqualTo(400);
    assertThat(replayed.errorCode()).isEqualTo("BANK_REQUEST_INVALID");
    assertThat(replayed.message()).isEqualTo("Bank rejected the request");
    // A terminal failure has no payment result, so the row is not a retrievable payment.
    assertThat(repository.get(id)).isEmpty();
  }

  private PaymentRecord record(UUID id) {
    return record(id, "ciphertext-not-the-pan", 100);
  }

  private PaymentRecord record(UUID id, String encryptedPan, int amount) {
    return new PaymentRecord(id, PaymentStatus.AUTHORIZED, "auth-code", 8877,
        encryptedPan, 4, 2030, "GBP", amount);
  }

  private PostPaymentResponse response(UUID id) {
    PostPaymentResponse response = new PostPaymentResponse();
    response.setId(id);
    response.setStatus(PaymentStatus.AUTHORIZED);
    response.setCardNumberLastFour(8877);
    response.setExpiryMonth(4);
    response.setExpiryYear(2030);
    response.setCurrency("GBP");
    response.setAmount(100);
    return response;
  }
}
