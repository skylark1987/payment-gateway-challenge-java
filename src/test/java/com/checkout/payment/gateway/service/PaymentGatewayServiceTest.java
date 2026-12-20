package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.ReplayedFailureException;
import com.checkout.payment.gateway.mapper.PaymentRequestMapper;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentGatewayService.PaymentOutcome;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/**
 * Unit tests for orchestration: the bank boundary is stubbed on a processor spy while idempotency
 * state uses real H2, so the real authorize/complete/failure-routing/retry path still runs.
 */
@ExtendWith(MockitoExtension.class)
class PaymentGatewayServiceTest {

  private PaymentsRepository repository;
  @Mock
  private PaymentRequestValidator validator;
  @Mock
  private PaymentRequestMapper requestMapper;
  @Mock
  private BankClient bankClient;

  private EmbeddedDatabase database;
  private CardDataCipher cipher;
  private PaymentResponseFactory responseFactory;
  private PaymentGatewayProcessor processor;
  private PaymentGatewayService service;

  @BeforeEach
  void setUp() {
    database = new EmbeddedDatabaseBuilder()
        .setType(EmbeddedDatabaseType.H2)
        .generateUniqueName(true)
        .addScript("classpath:schema.sql")
        .build();
    // The idempotency state machine runs against real H2; complete/get stay spyable for assertions.
    repository = spy(new PaymentsRepository(new JdbcTemplate(database)));
    cipher = new CardDataCipher(TEST_KEY);
    responseFactory = new PaymentResponseFactory();
    // Stub only the bank boundary; the real authorize/retry/complete/failure path still runs.
    processor = spy(new PaymentGatewayProcessor(
        requestMapper, bankClient, repository, cipher));
    service = new PaymentGatewayService(repository, validator, responseFactory, cipher, processor);
  }

  @AfterEach
  void tearDown() {
    database.shutdown();
  }

  private static final String TEST_KEY =
      java.util.Base64.getEncoder().encodeToString(
          "01234567890123456789012345678901".getBytes(java.nio.charset.StandardCharsets.UTF_8));

  @Test
  void processesPaymentAndStoresBankOutcomeWithPublicResponse() {
    PostPaymentRequest request = request();
    when(validator.validate(request)).thenReturn(Optional.empty());
    doAnswer(authorizedRecord())
        .when(processor).authorizePayment(eq(request), any(UUID.class));

    PaymentOutcome outcome = service.processPayment(request, "created-key");
    assertThat(outcome.response().getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(outcome.response().getCardNumberLastFour()).isEqualTo(8877);
    assertThat(outcome.response().getCurrency()).isEqualTo("GBP");
    assertThat(outcome.response().getAmount()).isEqualTo(100);
    assertThat(outcome.replayed()).isFalse();

    ArgumentCaptor<PaymentRecord> records = ArgumentCaptor.forClass(PaymentRecord.class);
    verify(repository).complete(eq("created-key"), records.capture());
    assertThat(records.getValue().status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(records.getValue().authorizationCode()).isEqualTo("auth-code");
    // The same generated id is used in the record, the response and as the bank idempotency key.
    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor).authorizePayment(eq(request), ids.capture());
    assertThat(records.getValue().id()).isEqualTo(ids.getValue());
    assertThat(outcome.response().getId()).isEqualTo(ids.getValue());
    // The mapper strips the internal authorization code from the public response.
    assertThat(outcome.response().toString()).doesNotContain("auth-code");

    // PAN is encrypted once at reservation, never written as plaintext.
    String storedPan = jdbcTemplate().queryForObject(
        "SELECT encrypted_card_number FROM payments WHERE idempotency_key = ?",
        String.class, "created-key");
    assertThat(storedPan).isNotEqualTo(request.getCardNumber());
    assertThat(cipher.decrypt(storedPan)).isEqualTo(request.getCardNumber());
  }

  @Test
  void rejectsInvalidRequestWithoutCallingBank() {
    PostPaymentRequest request = request();
    when(validator.validate(request))
        .thenReturn(Optional.of("CVV must contain 3 or 4 numeric characters"));

    assertThatThrownBy(() -> service.processPayment(request, "rejected-key"))
        .isInstanceOf(PaymentRejectedException.class);

    // The key is reserved and moves to FAILED, but the bank is never called.
    verify(repository).fail(eq("rejected-key"), any());
    verifyNoInteractions(processor);
  }

  @Test
  void missingOrBlankKeyIsRejectedBeforeReservingAnything() {
    assertThatThrownBy(() -> service.processPayment(request(), null))
        .isInstanceOf(com.checkout.payment.gateway.exception.IdempotencyKeyRequiredException.class);
    assertThatThrownBy(() -> service.processPayment(request(), "  "))
        .isInstanceOf(com.checkout.payment.gateway.exception.IdempotencyKeyRequiredException.class);
    verifyNoInteractions(repository, processor);
  }

  @Test
  void replaysTheFirstResponseForTheSameIdempotencyKey() {
    PostPaymentRequest request = request();
    when(validator.validate(request)).thenReturn(Optional.empty());
    doAnswer(authorizedRecord())
        .when(processor).authorizePayment(eq(request), any(UUID.class));

    PostPaymentResponse first = service.processPayment(request, "key-1").response();
    PaymentOutcome replay = service.processPayment(request, "key-1");
    // The replay is restored from H2, so compare its contents rather than object identity.
    assertThat(replay.response()).usingRecursiveComparison().isEqualTo(first);
    assertThat(replay.replayed()).isTrue(); // completed key → replay, controller will answer 200

    PostPaymentResponse other = service.processPayment(request, "key-2").response();
    assertThat(other.getId()).isNotEqualTo(first.getId());
    verify(processor, times(2)).authorizePayment(eq(request), any(UUID.class));
  }

  @Test
  void rejectsSameKeyWithDifferentRequestBody() {
    PostPaymentRequest request = request();
    when(validator.validate(request)).thenReturn(Optional.empty());
    doAnswer(authorizedRecord())
        .when(processor).authorizePayment(any(), any(UUID.class));

    service.processPayment(request, "key-1");
    request.setAmount(200);

    assertThatThrownBy(() -> service.processPayment(request, "key-1"))
        .isInstanceOf(IdempotencyConflictException.class);
    verify(processor, times(1)).authorizePayment(any(), any(UUID.class));
  }

  @Test
  void retryableFailureKeepsPaymentIdSoBankSeesTheSameKey() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    doThrow(new BankUnavailableException("bank down"))
        .doAnswer(authorizedRecord())
        .when(processor).authorizePayment(any(), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "retry-key"))
        .isInstanceOf(BankUnavailableException.class);
    // A client retry of a RETRYABLE key is rejected; the worker owns the retry.
    assertThatThrownBy(() -> service.processPayment(request, "retry-key"))
        .isInstanceOf(IdempotencyInProgressException.class);
    assertThat(processor.retryPendingPayments(Instant.now().plusSeconds(300))).isEqualTo(1);

    // The worker reused the original payment id, so the bank saw the same idempotency key.
    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor, times(2)).authorizePayment(any(), ids.capture());
    assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
    // Once the retry completes, the key behaves like any other completed key.
    PaymentOutcome replay = service.processPayment(request, "retry-key");
    assertThat(replay.response().getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(replay.response().getId()).isEqualTo(ids.getAllValues().get(0));
    assertThat(replay.replayed()).isTrue();
    verify(processor, times(2)).authorizePayment(any(), any(UUID.class));
  }

  @Test
  void unexpectedErrorAfterBankCallIsRetryableAndReusesThePaymentId() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    doAnswer(authorizedRecord())
        .when(processor).authorizePayment(any(), any(UUID.class));
    // The failure happens after the bank call: persistence throws an unmarked RuntimeException.
    doThrow(new IllegalStateException("persistence blew up"))
        .doNothing()
        .when(repository).complete(anyString(), any(PaymentRecord.class));

    assertThatThrownBy(() -> service.processPayment(request, "unexpected-key"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(processor.retryPendingPayments(Instant.now().plusSeconds(300))).isEqualTo(1);

    // The unexpected 500 was kept as RETRYABLE, not frozen as FAILED: same id reached the bank twice.
    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor, times(2)).authorizePayment(any(), ids.capture());
    assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
  }

  @Test
  void terminalFailureIsStoredAndReplayedOnRetry() {
    PostPaymentRequest request = request();
    when(validator.validate(request)).thenReturn(Optional.of("Invalid CVV"));

    assertThatThrownBy(() -> service.processPayment(request, "rejected-key"))
        .isInstanceOf(PaymentRejectedException.class);

    ReplayedFailureException replay = catchThrowableOfType(
        () -> service.processPayment(request, "rejected-key"), ReplayedFailureException.class);
    assertThat(replay).isNotNull();
    assertThat(replay.errorCode()).isEqualTo(ErrorCode.PAYMENT_REJECTED);
    // Only the code is stored; the validation message is not replayed verbatim.
    assertThat(jdbcTemplate().queryForObject(
        "SELECT error_code FROM payments WHERE idempotency_key = ?", String.class, "rejected-key"))
        .isEqualTo("PAYMENT_REJECTED");
    verifyNoInteractions(processor);
  }

  @Test
  void concurrentRequestsWithSameKeyCallBankOnceAndRejectTheRest() throws Exception {
    PostPaymentRequest request = request();
    CountDownLatch bankEntered = new CountDownLatch(1);
    CountDownLatch releaseBank = new CountDownLatch(1);
    when(validator.validate(request)).thenReturn(Optional.empty());
    doAnswer(invocation -> {
      bankEntered.countDown();
      releaseBank.await(5, TimeUnit.SECONDS);
      return record(PaymentStatus.AUTHORIZED, invocation.getArgument(1));
    }).when(processor).authorizePayment(eq(request), any(UUID.class));

    ExecutorService pool = Executors.newFixedThreadPool(8);
    CountDownLatch rejected = new CountDownLatch(7);
    AtomicInteger succeeded = new AtomicInteger();
    AtomicInteger inProgress = new AtomicInteger();
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        futures.add(pool.submit(() -> {
          try {
            service.processPayment(request, "concurrent-key");
            succeeded.incrementAndGet();
          } catch (IdempotencyInProgressException ex) {
            inProgress.incrementAndGet();
            rejected.countDown();
          }
          return null;
        }));
      }
      assertThat(bankEntered.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(rejected.await(5, TimeUnit.SECONDS)).isTrue();
      releaseBank.countDown();
      for (Future<?> future : futures) {
        future.get(5, TimeUnit.SECONDS);
      }
    } finally {
      releaseBank.countDown();
      pool.shutdownNow();
    }
    assertThat(succeeded.get()).isEqualTo(1);
    assertThat(inProgress.get()).isEqualTo(7);
    verify(processor, times(1)).authorizePayment(eq(request), any(UUID.class));
  }

  @Test
  void mapsStoredRecordToPublicResponseOnGet() {
    UUID id = UUID.randomUUID();
    doReturn(Optional.of(record(PaymentStatus.AUTHORIZED, id)))
        .when(repository).get(id);

    GetPaymentResponse response = service.getPaymentById(id);
    assertThat(response.getId()).isEqualTo(id);
    assertThat(response.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(response.getCardNumberLastFour()).isEqualTo(8877);
    assertThat(response.toString()).doesNotContain("auth-code");
  }

  @Test
  void mapsPendingRecordToPublicResponseOnGet() {
    UUID id = UUID.randomUUID();
    doReturn(Optional.of(record(PaymentStatus.PENDING, id)))
        .when(repository).get(id);

    GetPaymentResponse response = service.getPaymentById(id);
    assertThat(response.getStatus()).isEqualTo(PaymentStatus.PENDING);
    assertThat(response.getCardNumberLastFour()).isEqualTo(8877);
  }

  @Test
  void throwsWhenPaymentIsNotFound() {
    UUID id = UUID.randomUUID();
    doReturn(Optional.empty()).when(repository).get(id);

    assertThatThrownBy(() -> service.getPaymentById(id))
        .isInstanceOf(EventProcessingException.class);
  }

  @Test
  void timeoutMarksRetryableAndWorkerReauthorizesWithSamePaymentId() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    // First call times out (transport failure), the second (background) call succeeds. The worker
    // rebuilds a new request object, so the stub must not match on the instance.
    doThrow(new BankUnavailableException("timeout"))
        .doAnswer(authorizedRecord())
        .when(processor).authorizePayment(any(), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "worker-key"))
        .isInstanceOf(BankUnavailableException.class);

    // The retryable row carried a snapshot; the worker rebuilds an equivalent request and retries.
    int attempted = processor.retryPendingPayments(Instant.now().plusSeconds(300));
    assertThat(attempted).isEqualTo(1);

    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor, times(2)).authorizePayment(any(), ids.capture());
    assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));

    // A completed key now replays the response rather than hitting the bank a third time.
    PostPaymentResponse replay = service.processPayment(request, "worker-key").response();
    assertThat(replay.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(replay.getId()).isEqualTo(ids.getAllValues().get(0));
    verify(processor, times(2)).authorizePayment(any(), any(UUID.class));
  }

  @Test
  void workerRebuiltRequestPreservesCardAndCvvFromEncryptedSnapshot() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    doThrow(new BankUnavailableException("timeout"))
        .doAnswer(authorizedRecord())
        .when(processor).authorizePayment(any(), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "snapshot-key"))
        .isInstanceOf(BankUnavailableException.class);
    processor.retryPendingPayments(Instant.now().plusSeconds(300));

    // The rebuilt request is a new object; capture the second call and check the sensitive fields.
    ArgumentCaptor<PostPaymentRequest> rebuilt = ArgumentCaptor.forClass(PostPaymentRequest.class);
    verify(processor, times(2)).authorizePayment(rebuilt.capture(), any(UUID.class));
    PostPaymentRequest retry = rebuilt.getAllValues().get(1);
    assertThat(retry.getCardNumber()).isEqualTo(request.getCardNumber());
    assertThat(retry.getCvv()).isEqualTo(request.getCvv());
    assertThat(retry.getExpiryMonth()).isEqualTo(request.getExpiryMonth());
    assertThat(retry.getExpiryYear()).isEqualTo(request.getExpiryYear());
    assertThat(retry.getCurrency()).isEqualTo(request.getCurrency());
    assertThat(retry.getAmount()).isEqualTo(request.getAmount());
  }

  @Test
  void cvvIsStoredOnlyAsCiphertextInTheSnapshot() {
    PostPaymentRequest request = request();
    when(validator.validate(request)).thenReturn(Optional.empty());
    doThrow(new BankUnavailableException("timeout"))
        .when(processor).authorizePayment(eq(request), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "cipher-key"))
        .isInstanceOf(BankUnavailableException.class);

    String storedCvv = jdbcTemplate().queryForObject(
        "SELECT encrypted_cvv FROM payments WHERE idempotency_key = ?", String.class, "cipher-key");
    assertThat(storedCvv).isNotEqualTo(request.getCvv());
    assertThat(cipher.decrypt(storedCvv)).isEqualTo(request.getCvv());
  }

  @Test
  void workerMovesTerminalFailureDuringRetryToFailedAndReplaysIt() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    doThrow(new BankUnavailableException("timeout"))
        .doThrow(new com.checkout.payment.gateway.exception.BankRequestInvalidException("bad"))
        .when(processor).authorizePayment(any(), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "terminal-worker-key"))
        .isInstanceOf(BankUnavailableException.class);
    processor.retryPendingPayments(Instant.now().plusSeconds(300));

    ReplayedFailureException replay = catchThrowableOfType(
        () -> service.processPayment(request, "terminal-worker-key"), ReplayedFailureException.class);
    assertThat(replay).isNotNull();
    assertThat(replay.errorCode()).isEqualTo(ErrorCode.BANK_REQUEST_INVALID);
    verify(processor, times(2)).authorizePayment(any(), any(UUID.class));
  }

  @Test
  void retryBudgetExhaustionIsStoredAndReplayedAsRetryExhausted() {
    PostPaymentRequest request = request();
    when(validator.validate(any())).thenReturn(Optional.empty());
    doThrow(new BankUnavailableException("bank down"))
        .when(processor).authorizePayment(any(), any(UUID.class));

    assertThatThrownBy(() -> service.processPayment(request, "exhaust-key"))
        .isInstanceOf(BankUnavailableException.class);

    for (int i = 0; i < 5; i++) {
      assertThat(processor.retryPendingPayments(Instant.now().plusSeconds(300))).isEqualTo(1);
    }

    ReplayedFailureException replay = catchThrowableOfType(
        () -> service.processPayment(request, "exhaust-key"), ReplayedFailureException.class);
    assertThat(replay).isNotNull();
    assertThat(replay.errorCode()).isEqualTo(ErrorCode.RETRY_EXHAUSTED);
    assertThat(jdbcTemplate().queryForObject(
        "SELECT error_code FROM payments WHERE idempotency_key = ?", String.class, "exhaust-key"))
        .isEqualTo("RETRY_EXHAUSTED");
    // One client attempt plus five background retries, then the row is terminal.
    verify(processor, times(6)).authorizePayment(any(), any(UUID.class));
  }

  private JdbcTemplate jdbcTemplate() {
    return new JdbcTemplate(database);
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

  /** Stubbed bank boundary: build the record around the id the processor actually received. */
  private Answer<PaymentRecord> authorizedRecord() {
    return invocation -> record(PaymentStatus.AUTHORIZED, invocation.getArgument(1));
  }

  private PaymentRecord record(PaymentStatus status, UUID id) {
    return new PaymentRecord(id, status, "auth-code", 8877, 4, 2030, "GBP", 100);
  }
}
