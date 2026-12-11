package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.exception.ReplayedFailureException;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.ErrorOutcome;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/** Unit tests for orchestration: collaborators are mocked, idempotency state uses real H2. */
@ExtendWith(MockitoExtension.class)
class PaymentGatewayServiceTest {

  private PaymentsRepository repository;
  @Mock
  private PaymentRequestValidator validator;
  @Mock
  private PaymentGatewayProcessor processor;
  @Mock
  private PaymentResponseFactory responseFactory;

  private EmbeddedDatabase database;
  private CardDataCipher cipher;
  private PaymentGatewayService service;

  @BeforeEach
  void setUp() {
    database = new EmbeddedDatabaseBuilder()
        .setType(EmbeddedDatabaseType.H2)
        .generateUniqueName(true)
        .addScript("classpath:schema.sql")
        .build();
    // The idempotency state machine runs against real H2; add/get stay spyable for assertions.
    repository = spy(new PaymentsRepository(new JdbcTemplate(database), new ObjectMapper()));
    cipher = new CardDataCipher(TEST_KEY);
    service = new PaymentGatewayService(
        repository, validator, processor, responseFactory, cipher);
  }

  @AfterEach
  void tearDown() {
    database.shutdown();
  }

  private static final String TEST_KEY =
      java.util.Base64.getEncoder().encodeToString(
          "01234567890123456789012345678901".getBytes(java.nio.charset.StandardCharsets.UTF_8));

  @Test
  void processesPaymentAndStoresInternalRecord() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class)))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    PaymentGatewayService.PaymentOutcome outcome = service.processPayment(request, null);
    assertThat(outcome.response()).isSameAs(response);
    assertThat(outcome.replayed()).isFalse();

    ArgumentCaptor<PaymentRecord> captor = ArgumentCaptor.forClass(PaymentRecord.class);
    verify(repository).add(captor.capture());
    assertThat(captor.getValue().status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(captor.getValue().authorizationCode()).isEqualTo("auth-code");
    // The PAN is stored as ciphertext, never plaintext, and round-trips through decryption.
    assertThat(captor.getValue().encryptedCardNumber()).isNotEqualTo(request.getCardNumber());
    assertThat(cipher.decrypt(captor.getValue().encryptedCardNumber()))
        .isEqualTo(request.getCardNumber());
    // The same generated id is used for the record, the response and the bank idempotency key.
    ArgumentCaptor<UUID> idCaptor = ArgumentCaptor.forClass(UUID.class);
    verify(processor).authorizePayment(eq(request), idCaptor.capture());
    assertThat(captor.getValue().id()).isEqualTo(idCaptor.getValue());
    verify(responseFactory).toResponse(captor.getValue());
  }

  @Test
  void rejectsInvalidRequestWithoutCallingBank() {
    PostPaymentRequest request = request();
    when(validator.validate(request))
        .thenReturn(Optional.of("CVV must contain 3 or 4 numeric characters"));

    assertThatThrownBy(() -> service.processPayment(request, null))
        .isInstanceOf(PaymentRejectedException.class);

    verifyNoInteractions(repository, processor, responseFactory);
  }

  @Test
  void replaysTheFirstResponseForTheSameIdempotencyKey() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class)))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    assertThat(service.processPayment(request, "key-1").response()).isSameAs(response);
    PaymentGatewayService.PaymentOutcome replay = service.processPayment(request, "key-1");
    // The replay is restored from H2, so compare its contents rather than object identity.
    assertThat(replay.response()).usingRecursiveComparison().isEqualTo(response);
    assertThat(replay.replayed()).isTrue(); // completed key → replay, controller will answer 200
    assertThat(service.processPayment(request, "key-2").response()).isSameAs(response);

    verify(processor, times(2)).authorizePayment(eq(request), any(UUID.class));
  }

  @Test
  void rejectsSameKeyWithDifferentRequestBody() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class)))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    service.processPayment(request, "key-1");
    request.setAmount(200);

    assertThatThrownBy(() -> service.processPayment(request, "key-1"))
        .isInstanceOf(IdempotencyConflictException.class);
    verify(processor, times(1)).authorizePayment(eq(request), any(UUID.class));
  }

  @Test
  void retryableFailureKeepsPaymentIdSoBankSeesTheSameKey() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class)))
        .thenThrow(new BankUnavailableException("bank down"))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    assertThatThrownBy(() -> service.processPayment(request, "retry-key"))
        .isInstanceOf(BankUnavailableException.class);
    PaymentGatewayService.PaymentOutcome retried = service.processPayment(request, "retry-key");
    assertThat(retried.response()).isSameAs(response);
    assertThat(retried.replayed()).isFalse(); // a real creation, not a replay of a failed attempt

    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor, times(2)).authorizePayment(eq(request), ids.capture());
    assertThat(ids.getAllValues().get(0)).isEqualTo(ids.getAllValues().get(1));
    // Once the retry completes, the key behaves like any other completed key.
    assertThat(service.processPayment(request, "retry-key").replayed()).isTrue();
    verify(processor, times(2)).authorizePayment(eq(request), any(UUID.class));
  }

  @Test
  void unexpectedErrorAfterBankCallIsRetryableAndReusesThePaymentId() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class)))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    // The failure happens after the bank call: response mapping throws an unmarked RuntimeException.
    when(responseFactory.toResponse(any(PaymentRecord.class)))
        .thenThrow(new IllegalStateException("mapping blew up"))
        .thenReturn(response);

    assertThatThrownBy(() -> service.processPayment(request, "unexpected-key"))
        .isInstanceOf(IllegalStateException.class);
    PaymentGatewayService.PaymentOutcome retried = service.processPayment(request, "unexpected-key");
    assertThat(retried.response()).isSameAs(response);
    assertThat(retried.replayed()).isFalse();

    // The unexpected 500 was kept as RETRYABLE, not frozen as FAILED: same id reached the bank twice.
    ArgumentCaptor<UUID> ids = ArgumentCaptor.forClass(UUID.class);
    verify(processor, times(2)).authorizePayment(eq(request), ids.capture());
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
    ErrorOutcome failure = replay.failure();
    assertThat(failure.status()).isEqualTo(400);
    assertThat(failure.errorCode()).isEqualTo("PAYMENT_REJECTED");
    assertThat(failure.message()).isEqualTo("Invalid CVV");
    verifyNoInteractions(processor, responseFactory);
  }

  @Test
  void concurrentRequestsWithSameKeyCallBankOnceAndRejectTheRest() throws Exception {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    CountDownLatch bankEntered = new CountDownLatch(1);
    CountDownLatch releaseBank = new CountDownLatch(1);
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(eq(request), any(UUID.class))).thenAnswer(invocation -> {
      bankEntered.countDown();
      releaseBank.await(5, TimeUnit.SECONDS);
      return new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code");
    });
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    ExecutorService pool = Executors.newFixedThreadPool(8);
    CountDownLatch rejected = new CountDownLatch(7);
    AtomicInteger succeeded = new AtomicInteger();
    AtomicInteger inProgress = new AtomicInteger();
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        futures.add(pool.submit(() -> {
          try {
            if (service.processPayment(request, "concurrent-key").response() == response) {
              succeeded.incrementAndGet();
            }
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
    PaymentRecord record = record(PaymentStatus.AUTHORIZED, id, "auth-code");
    GetPaymentResponse response = getResponse(PaymentStatus.AUTHORIZED, id);
    doReturn(Optional.of(record)).when(repository).get(id);
    when(responseFactory.toGetResponse(record)).thenReturn(response);

    assertThat(service.getPaymentById(id)).isSameAs(response);
    verify(responseFactory).toGetResponse(record);
  }

  @Test
  void reconcilesCardNumberByDecryptingStoredRecord() {
    UUID id = UUID.randomUUID();
    PaymentRecord record = record(PaymentStatus.AUTHORIZED, id, "auth-code");
    doReturn(Optional.of(record)).when(repository).get(id);

    assertThat(service.getCardNumberForReconciliation(id)).isEqualTo("2222405343248877");
    verifyNoInteractions(responseFactory); // decryption never flows through the public DTO factory
  }

  @Test
  void throwsWhenPaymentIsNotFound() {
    UUID id = UUID.randomUUID();
    doReturn(Optional.empty()).when(repository).get(id);

    assertThatThrownBy(() -> service.getPaymentById(id))
        .isInstanceOf(EventProcessingException.class);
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

  private PaymentRecord record(PaymentStatus status, UUID id, String authorizationCode) {
    return new PaymentRecord(id, status, authorizationCode, 8877,
        cipher.encrypt("2222405343248877"), 4, 2030, "GBP", 100);
  }

  private PostPaymentResponse response(PaymentStatus status, UUID id) {
    PostPaymentResponse response = new PostPaymentResponse();
    response.setId(id);
    response.setStatus(status);
    response.setCardNumberLastFour(8877);
    response.setExpiryMonth(4);
    response.setExpiryYear(2030);
    response.setCurrency("GBP");
    response.setAmount(100);
    return response;
  }

  private GetPaymentResponse getResponse(PaymentStatus status, UUID id) {
    GetPaymentResponse response = new GetPaymentResponse();
    response.setId(id);
    response.setStatus(status);
    response.setCardNumberLastFour(8877);
    response.setExpiryMonth(4);
    response.setExpiryYear(2030);
    response.setCurrency("GBP");
    response.setAmount(100);
    return response;
  }
}
