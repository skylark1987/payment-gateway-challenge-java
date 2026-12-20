package com.checkout.payment.gateway.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.checkout.payment.gateway.configuration.BankProperties;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class BankClientTest {

  private static final String BANK_URL = "http://localhost:8080";
  private static final String PAYMENT_ID = "8a2e5f14-8b1e-4a0c-a3d5-0f7c1c9b6f11";

  private RestTemplate restTemplate;
  private MockRestServiceServer server;
  private BankClient bankClient;

  @BeforeEach
  void setUp() {
    restTemplate = new RestTemplate();
    server = MockRestServiceServer.bindTo(restTemplate).build();
    bankClient = new HttpBankClient(restTemplate,
        new BankProperties(BANK_URL, Duration.ofSeconds(10), Duration.ofSeconds(10)));
  }

  @Test
  void sendsBankWireFormatAndMapsAuthorization() {
    server.expect(requestTo(BANK_URL + "/payments"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Idempotency-Key", PAYMENT_ID))
        .andExpect(content().json("""
            {
              "card_number": "2222405343248877",
              "expiry_date": "04/2030",
              "currency": "GBP",
              "amount": 100,
              "cvv": "123"
            }
            """, true))
        .andRespond(withSuccess("""
            {"authorized": true, "authorization_code": "auth-123"}
            """, MediaType.APPLICATION_JSON));

    BankPaymentResponse response = bankClient.authorize(request(), PAYMENT_ID);

    assertThat(response.getAuthorized()).isTrue();
    assertThat(response.getAuthorizationCode()).isEqualTo("auth-123");
    server.verify();
  }

  @Test
  void mapsDeclinedResponse() {
    server.expect(requestTo(BANK_URL + "/payments"))
        .andRespond(withSuccess("""
            {"authorized": false, "authorization_code": ""}
            """, MediaType.APPLICATION_JSON));

    assertThat(bankClient.authorize(request(), PAYMENT_ID).getAuthorized()).isFalse();
    server.verify();
  }

  @Test
  void whenBankReturns503ThenBankUnavailableIsThrown() {
    server.expect(requestTo(BANK_URL + "/payments"))
        .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

    assertThatThrownBy(() -> bankClient.authorize(request(), PAYMENT_ID))
        .isInstanceOf(BankUnavailableException.class);
    server.verify();
  }

  @Test
  void whenBankReturns400ThenBankRequestInvalidIsThrown() {
    server.expect(requestTo(BANK_URL + "/payments"))
        .andRespond(withStatus(HttpStatus.BAD_REQUEST));

    assertThatThrownBy(() -> bankClient.authorize(request(), PAYMENT_ID))
        .isInstanceOf(BankRequestInvalidException.class);
    server.verify();
  }

  @Test
  void whenBankCannotBeReachedThenBankUnavailableIsThrown() {
    server.expect(requestTo(BANK_URL + "/payments"))
        .andRespond(withException(new IOException("connection refused")));

    assertThatThrownBy(() -> bankClient.authorize(request(), PAYMENT_ID))
        .isInstanceOf(BankUnavailableException.class);
    server.verify();
  }

  private BankPaymentRequest request() {
    return new BankPaymentRequest(
        "2222405343248877", "04/2030", "GBP", 100, "123");
  }
}
