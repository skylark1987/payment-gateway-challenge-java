package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.mapper.PaymentResponseFactory;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.validation.PaymentRequestValidator;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit tests for orchestration: collaborators are mocked, so no Spring context is needed. */
@ExtendWith(MockitoExtension.class)
class PaymentGatewayServiceTest {

  @Mock
  private PaymentsRepository repository;
  @Mock
  private PaymentRequestValidator validator;
  @Mock
  private PaymentGatewayProcessor processor;
  @Mock
  private PaymentResponseFactory responseFactory;

  private PaymentGatewayService service;

  @BeforeEach
  void setUp() {
    service = new PaymentGatewayService(repository, validator, processor, responseFactory);
  }

  @Test
  void processesPaymentAndStoresInternalRecord() {
    PostPaymentRequest request = request();
    PostPaymentResponse response = response(PaymentStatus.AUTHORIZED, UUID.randomUUID());
    when(validator.validate(request)).thenReturn(Optional.empty());
    when(processor.authorizePayment(request))
        .thenReturn(new AuthorizationResult(PaymentStatus.AUTHORIZED, "auth-code"));
    when(responseFactory.toResponse(any(PaymentRecord.class))).thenReturn(response);

    assertThat(service.processPayment(request)).isSameAs(response);

    ArgumentCaptor<PaymentRecord> captor = ArgumentCaptor.forClass(PaymentRecord.class);
    verify(repository).add(captor.capture());
    assertThat(captor.getValue().status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(captor.getValue().authorizationCode()).isEqualTo("auth-code");
    verify(processor).authorizePayment(request);
    verify(responseFactory).toResponse(captor.getValue());
  }

  @Test
  void rejectsInvalidRequestWithoutCallingBank() {
    PostPaymentRequest request = request();
    when(validator.validate(request))
        .thenReturn(Optional.of("CVV must contain 3 or 4 numeric characters"));

    assertThatThrownBy(() -> service.processPayment(request))
        .isInstanceOf(PaymentRejectedException.class);

    verifyNoInteractions(repository, processor, responseFactory);
  }

  @Test
  void mapsStoredRecordToPublicResponseOnGet() {
    UUID id = UUID.randomUUID();
    PaymentRecord record = record(PaymentStatus.AUTHORIZED, id, "auth-code");
    GetPaymentResponse response = getResponse(PaymentStatus.AUTHORIZED, id);
    when(repository.get(id)).thenReturn(Optional.of(record));
    when(responseFactory.toGetResponse(record)).thenReturn(response);

    assertThat(service.getPaymentById(id)).isSameAs(response);
    verify(responseFactory).toGetResponse(record);
  }

  @Test
  void throwsWhenPaymentIsNotFound() {
    UUID id = UUID.randomUUID();
    when(repository.get(id)).thenReturn(Optional.empty());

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
    return new PaymentRecord(id, status, authorizationCode, 8877, 4, 2030, "GBP", 100);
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
