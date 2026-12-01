package com.checkout.payment.gateway.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.InvalidIdempotencyKeyException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.repository.InMemoryPaymentsRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IdempotencyHandlerTest {

  private InMemoryPaymentsRepository repository;
  private IdempotencyHandler handler;
  private UUID allocatedId;

  @BeforeEach
  void setUp() {
    repository = new InMemoryPaymentsRepository();
    allocatedId = UUID.randomUUID();
    handler = new IdempotencyHandler(repository, () -> allocatedId);
  }

  @Test
  void normalizesValidKeyAndRejectsMalformedKey() {
    assertThat(handler.normalizeKey(" idem-1 ")).isEqualTo("idem-1");
    assertThat(handler.normalizeKey(null)).isNull();
    assertThatThrownBy(() -> handler.normalizeKey("bad key!"))
        .isInstanceOf(InvalidIdempotencyKeyException.class);
  }

  @Test
  void allocatesIdBeforeActionAndStoresPayment() {
    PostPaymentRequest request = request();
    AtomicInteger calls = new AtomicInteger();

    PaymentRecord result = handler.execute(null, request, id -> {
      assertThat(id).isEqualTo(allocatedId);
      calls.incrementAndGet();
      return record(id);
    });

    assertThat(calls.get()).isEqualTo(1);
    assertThat(result.id()).isEqualTo(allocatedId);
    assertThat(result.authorizationCode()).isEqualTo("auth-code");
    assertThat(repository.get(allocatedId)).contains(result);
  }

  @Test
  void replaysWinnerResultUsingThePreallocatedId() {
    PostPaymentRequest request = request();
    AtomicInteger calls = new AtomicInteger();

    assertThat(handler.execute("idem-1", request, id -> {
      calls.incrementAndGet();
      return record(id);
    }).id()).isEqualTo(allocatedId);
    assertThat(handler.execute("idem-1", request, id -> {
      calls.incrementAndGet();
      throw new AssertionError("replay must not run the action");
    }).id()).isEqualTo(allocatedId);

    assertThat(calls.get()).isEqualTo(1);
    assertThat(repository.get(allocatedId)).isPresent();
  }

  @Test
  void throwsConflictForSameKeyWithDifferentRequest() {
    PostPaymentRequest original = request();
    handler.execute("idem-1", original, this::record);

    PostPaymentRequest different = request();
    different.setAmount(999);
    assertThatThrownBy(() -> handler.execute("idem-1", different, this::record))
        .isInstanceOf(IdempotencyConflictException.class);
  }

  @Test
  void loserIsToldInProgressWithAllocatedIdWhileWinnerStillProcessing() throws Exception {
    PostPaymentRequest request = request();
    CountDownLatch winnerInAction = new CountDownLatch(1);
    CountDownLatch releaseWinner = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);

    Future<PaymentRecord> first = pool.submit(() -> handler.execute("idem-progress", request,
        id -> {
          winnerInAction.countDown();
          await(releaseWinner);
          return record(id);
        }));

    assertThat(winnerInAction.await(2, TimeUnit.SECONDS)).isTrue();
    // Key is reserved with an id but no record yet -> in-progress 409, no second bank call.
    assertThatThrownBy(() -> handler.execute("idem-progress", request, id -> {
      throw new AssertionError("loser must not run the action");
    }))
        .isInstanceOfSatisfying(IdempotencyInProgressException.class,
            ex -> assertThat(ex.getPaymentId()).isEqualTo(allocatedId));
    assertThat(handler.isPending(allocatedId)).isTrue();

    releaseWinner.countDown();
    assertThat(first.get(2, TimeUnit.SECONDS).id()).isEqualTo(allocatedId);
    // The reservation stays, but the result is now in the repository, so GET resolves to 200.
    assertThat(handler.isPending(allocatedId)).isTrue();
    assertThat(repository.get(allocatedId)).isPresent();
    // Retry after the winner finished -> replay.
    assertThat(handler.execute("idem-progress", request, id -> {
      throw new AssertionError("replay must not run the action");
    }).id()).isEqualTo(allocatedId);
    pool.shutdownNow();
  }

  @Test
  void concurrentCallsWithSameKeyExecuteActionOnlyOnce() throws Exception {
    PostPaymentRequest request = request();
    AtomicInteger calls = new AtomicInteger();
    ExecutorService pool = Executors.newFixedThreadPool(8);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Object>> futures = new ArrayList<>();

    for (int i = 0; i < 8; i++) {
      futures.add(pool.submit(() -> {
        await(start);
        try {
          return handler.execute("idem-race", request, id -> {
            calls.incrementAndGet();
            sleep(20);
            return record(id);
          });
        } catch (IdempotencyInProgressException ex) {
          return ex;
        }
      }));
    }

    start.countDown();
    List<Object> outcomes = new ArrayList<>();
    for (Future<Object> future : futures) {
      outcomes.add(future.get());
    }
    pool.shutdownNow();

    assertThat(calls.get()).isEqualTo(1);
    long completed = outcomes.stream().filter(PaymentRecord.class::isInstance).count();
    long inProgress = outcomes.stream().filter(IdempotencyInProgressException.class::isInstance)
        .count();
    assertThat(completed + inProgress).isEqualTo(8);
    PaymentRecord winner = outcomes.stream()
        .filter(PaymentRecord.class::isInstance)
        .map(PaymentRecord.class::cast)
        .findFirst().orElseThrow();
    assertThat(winner.id()).isEqualTo(allocatedId);
    assertThat(repository.get(allocatedId)).contains(winner);
  }

  @Test
  void failureReleasesKeySoSameKeyCanBeRetried() {
    PostPaymentRequest request = request();
    AtomicInteger calls = new AtomicInteger();

    assertThatThrownBy(() -> handler.execute("idem-retry", request, id -> {
      calls.incrementAndGet();
      throw new BankUnavailableException("down");
    })).isInstanceOf(BankUnavailableException.class);

    assertThat(handler.execute("idem-retry", request, id -> {
      calls.incrementAndGet();
      return record(id);
    }).id()).isEqualTo(allocatedId);

    assertThat(calls.get()).isEqualTo(2);
    assertThat(repository.get(allocatedId)).isPresent();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(ex);
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(ex);
    }
  }

  private PostPaymentRequest request() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber("2222405343248877");
    request.setExpiryMonth(4);
    request.setExpiryYear(2030);
    request.setCurrency("GBP");
    request.setAmount(100);
    request.setCvv("123");
    return request;
  }

  private PaymentRecord record(UUID id) {
    return new PaymentRecord(
        id, PaymentStatus.AUTHORIZED, "auth-code", 8877, 4, 2030, "GBP", 100);
  }
}
