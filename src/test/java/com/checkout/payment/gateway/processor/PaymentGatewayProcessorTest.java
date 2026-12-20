package com.checkout.payment.gateway.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.ErrorCode;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.mapper.PaymentRequestMapper;
import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.checkout.payment.gateway.worker.RetryBackoff;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Verifies the processor owns only translation and authorization; metrics are in the aspect. */
@ExtendWith(MockitoExtension.class)
class PaymentGatewayProcessorTest {

  @Mock
  private PaymentRequestMapper requestMapper;
  @Mock
  private BankClient bankClient;
  @Mock
  private PaymentsRepository repository;
  @Mock
  private CardDataCipher cardDataCipher;

  private PaymentGatewayProcessor processor;
  private final UUID paymentId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    processor = new PaymentGatewayProcessor(requestMapper, bankClient, repository, cardDataCipher);
  }

  @Test
  void authorizeStoresTheRecordAndReturnsItWithoutBuildingAResponse() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString()))
        .thenReturn(new BankPaymentResponse(true, "code"));

    PaymentRecord record = processor.authorize("key", paymentId, request);

    assertThat(record.id()).isEqualTo(paymentId);
    assertThat(record.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(record.authorizationCode()).isEqualTo("code");
    verify(repository).complete(eq("key"), eq(record));
  }

  @Test
  void translatesRequestAndReturnsStatusWithAuthorizationCode() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString())).thenReturn(new BankPaymentResponse(true, "code"));

    PaymentRecord result = processor.authorizePayment(request, paymentId);

    assertThat(result.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(result.authorizationCode()).isEqualTo("code");
    verify(bankClient).authorize(bankRequest, paymentId.toString());
  }

  @Test
  void mapsDeclinedResponseToDeclinedStatus() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString())).thenReturn(new BankPaymentResponse(false, ""));

    PaymentRecord result = processor.authorizePayment(request, paymentId);

    assertThat(result.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(result.authorizationCode()).isEmpty();
  }

  @Test
  void propagatesBankUnavailable() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString())).thenThrow(new BankUnavailableException("down"));

    assertThatThrownBy(() -> processor.authorizePayment(request, paymentId))
        .isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void propagatesBankRequestInvalid() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString()))
        .thenThrow(new BankRequestInvalidException("bad bank request"));

    assertThatThrownBy(() -> processor.authorizePayment(request, paymentId))
        .isInstanceOf(BankRequestInvalidException.class);
  }

  @Test
  void doesNotCallBankWhenMappingFails() {
    PostPaymentRequest request = request();
    when(requestMapper.toBankRequest(request)).thenThrow(new IllegalStateException("bad request"));

    assertThatThrownBy(() -> processor.authorizePayment(request, paymentId))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(bankClient);
  }

  @Test
  void transientFailureSchedulesTheNextPerRecordRetry() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString()))
        .thenThrow(new BankUnavailableException("down"));

    assertThatThrownBy(() -> processor.authorize("key", paymentId, request, 1))
        .isInstanceOf(BankUnavailableException.class);

    verify(repository).markRetryable(eq("key"), anyLong());
  }

  @Test
  void exhaustingTheRetryBudgetStoresRetryExhausted() {
    PaymentGatewayProcessor limited = new PaymentGatewayProcessor(
        requestMapper, bankClient, repository, cardDataCipher, 2,
        new RetryBackoff(1000, 8000, 0, new Random(7)));
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString()))
        .thenThrow(new BankUnavailableException("down"));

    assertThatThrownBy(() -> limited.authorize("key", paymentId, request, 2))
        .isInstanceOf(BankUnavailableException.class);

    verify(repository).fail("key", ErrorCode.RETRY_EXHAUSTED);
  }

  @Test
  void bankFourHundredStillFailsTerminallyDuringARetry() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest, paymentId.toString()))
        .thenThrow(new BankRequestInvalidException("bad bank request"));

    assertThatThrownBy(() -> processor.authorize("key", paymentId, request, 1))
        .isInstanceOf(BankRequestInvalidException.class);

    verify(repository).fail("key", ErrorCode.BANK_REQUEST_INVALID);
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

  private BankPaymentRequest bankRequest() {
    return new BankPaymentRequest("2222405343248877", "04/2030", "GBP", 100, "123");
  }
}
