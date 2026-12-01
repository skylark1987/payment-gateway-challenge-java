package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyInProgressException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.idempotency.IdempotencyHandler;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit tests for orchestration: collaborators are mocked, so no Spring context is needed. */
@ExtendWith(MockitoExtension.class)
class PaymentGatewayServiceTest {

  @Mock
  private PaymentsRepository repository;
  @Mock
  private IdempotencyHandler idempotencyHandler;
  @Mock
  private PaymentRequestValidator validator;
  @Mock
  private PaymentGatewayProcessor processor;
  @Mock
  private PaymentResponseFactory responseFactory;

  private PaymentGatewayService service;

  @BeforeEach
  void setUp() {
    service = new PaymentGatewayService(
        repository, idempotencyHandler, validator, processor, responseFactory);
  }

  @Test
  void processesPaymentThroughHandlerAction() {
    PostPaymentRequest request = request();
    UUID id = UUID.randomUUID();
    PaymentRecord record = record(PaymentStatus.AUTHORIZED, id, "auth-code");
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, id);
    runActionWhenHandlerExecutes(id);
    when(validator.validate(request)).thenReturn(List.of());
    when(processor.authorizePayment(request))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(record)).thenReturn(response);

    assertThat(service.processPayment(request, null)).isSameAs(response);

    verify(idempotencyHandler).normalizeKey(null);
    verify(idempotencyHandler).execute(isNull(), eq(request), any());
    verify(processor).authorizePayment(request);
    verify(responseFactory).toResponse(record);
  }

  @Test
  void replayedResponseSkipsValidationAndBank() {
    PostPaymentRequest request = request();
    PaymentRecord replayed = record(PaymentStatus.AUTHORIZED, UUID.randomUUID(), "auth-code");
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, replayed.id());
    when(idempotencyHandler.normalizeKey(" idem-1 ")).thenReturn("idem-1");
    when(idempotencyHandler.execute(eq("idem-1"), eq(request), any()))
        .thenReturn(replayed);
    when(responseFactory.toResponse(replayed)).thenReturn(response);

    assertThat(service.processPayment(request, " idem-1 ")).isSameAs(response);

    verifyNoInteractions(validator, processor, repository);
  }

  @Test
  void rejectsInvalidRequestInsideHandlerAction() {
    PostPaymentRequest request = request();
    runActionWhenHandlerExecutes(UUID.randomUUID());
    when(validator.validate(request))
        .thenReturn(List.of("CVV must contain 3 or 4 numeric characters"));

    assertThatThrownBy(() -> service.processPayment(request, null))
        .isInstanceOf(PaymentRejectedException.class);

    verifyNoInteractions(processor, responseFactory);
  }

  @Test
  void mapsStoredRecordToPublicResponseOnGet() {
    UUID id = UUID.randomUUID();
    PaymentRecord record = record(PaymentStatus.AUTHORIZED, id, "auth-code");
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, id);
    when(repository.get(id)).thenReturn(Optional.of(record));
    when(responseFactory.toResponse(record)).thenReturn(response);

    assertThat(service.getPaymentById(id)).isSameAs(response);
  }

  @Test
  void throwsWhenPaymentIsNotFound() {
    UUID id = UUID.randomUUID();
    when(repository.get(id)).thenReturn(Optional.empty());
    when(idempotencyHandler.isPending(id)).thenReturn(false);

    assertThatThrownBy(() -> service.getPaymentById(id))
        .isInstanceOf(EventProcessingException.class);
  }

  @Test
  void reportsInProgressForReservedButUnfinishedPayment() {
    UUID id = UUID.randomUUID();
    when(repository.get(id)).thenReturn(Optional.empty());
    when(idempotencyHandler.isPending(id)).thenReturn(true);

    assertThatThrownBy(() -> service.getPaymentById(id))
        .isInstanceOf(IdempotencyInProgressException.class)
        .extracting("paymentId").isEqualTo(id);
  }

  @SuppressWarnings("unchecked")
  private void runActionWhenHandlerExecutes(UUID id) {
    when(idempotencyHandler.execute(any(), any(), any())).thenAnswer(invocation -> {
      Function<UUID, PaymentRecord> action = invocation.getArgument(2);
      return action.apply(id);
    });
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
    return new PaymentRecord(
        id, status, authorizationCode, 8877, 4, 2030, "GBP", 100);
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
}
