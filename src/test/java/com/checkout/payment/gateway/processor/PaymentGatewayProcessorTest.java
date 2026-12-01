package com.checkout.payment.gateway.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.mapper.PaymentRequestMapper;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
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

  private PaymentGatewayProcessor processor;

  @BeforeEach
  void setUp() {
    processor = new PaymentGatewayProcessor(requestMapper, bankClient);
  }

  @Test
  void translatesRequestAndReturnsStatusWithAuthorizationCode() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest)).thenReturn(new BankPaymentResponse(true, "code"));

    AuthorizationResult result = processor.authorizePayment(request);

    assertThat(result.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(result.authorizationCode()).isEqualTo("code");
    verify(bankClient).authorize(bankRequest);
  }

  @Test
  void mapsDeclinedResponseToDeclinedStatus() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest)).thenReturn(new BankPaymentResponse(false, ""));

    AuthorizationResult result = processor.authorizePayment(request);

    assertThat(result.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(result.authorizationCode()).isEmpty();
  }

  @Test
  void propagatesBankUnavailable() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest)).thenThrow(new BankUnavailableException("down"));

    assertThatThrownBy(() -> processor.authorizePayment(request))
        .isInstanceOf(BankUnavailableException.class);
  }

  @Test
  void propagatesBankRequestInvalid() {
    PostPaymentRequest request = request();
    BankPaymentRequest bankRequest = bankRequest();
    when(requestMapper.toBankRequest(request)).thenReturn(bankRequest);
    when(bankClient.authorize(bankRequest))
        .thenThrow(new BankRequestInvalidException("bad bank request"));

    assertThatThrownBy(() -> processor.authorizePayment(request))
        .isInstanceOf(BankRequestInvalidException.class);
  }

  @Test
  void doesNotCallBankWhenMappingFails() {
    PostPaymentRequest request = request();
    when(requestMapper.toBankRequest(request)).thenThrow(new IllegalStateException("bad request"));

    assertThatThrownBy(() -> processor.authorizePayment(request))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(bankClient);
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
