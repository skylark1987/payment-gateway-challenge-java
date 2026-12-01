package com.checkout.payment.gateway.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentGatewayControllerTest {

  private static final String VALID_CARD = "2222405343248877";

  @Autowired
  private MockMvc mvc;

  @Autowired
  private PaymentsRepository paymentsRepository;

  @MockBean
  private BankClient bankClient;

  @Test
  void whenPaymentWithIdExistThenCorrectPaymentIsReturned() throws Exception {
    PaymentRecord payment = new PaymentRecord(
        UUID.randomUUID(), PaymentStatus.AUTHORIZED, "auth-code",
        4321, 12, 2030, "USD", 10);

    paymentsRepository.add(payment);

    mvc.perform(get("/payment/" + payment.id()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(payment.id().toString()))
        .andExpect(jsonPath("$.status").value(payment.status().getName()))
        .andExpect(jsonPath("$.cardNumberLastFour").value(payment.cardNumberLastFour()))
        .andExpect(jsonPath("$.expiryMonth").value(payment.expiryMonth()))
        .andExpect(jsonPath("$.expiryYear").value(payment.expiryYear()))
        .andExpect(jsonPath("$.currency").value(payment.currency()))
        .andExpect(jsonPath("$.amount").value(payment.amount()))
        .andExpect(content().string(not(containsString("auth-code"))));
  }

  @Test
  void whenPaymentWithIdDoesNotExistThen404IsReturned() throws Exception {
    mvc.perform(get("/payment/" + UUID.randomUUID()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("PAYMENT_NOT_FOUND"))
        .andExpect(jsonPath("$.message").value("Page not found"));
  }

  @Test
  void whenPathIdIsNotAUuidThen400IsReturned() throws Exception {
    mvc.perform(get("/payment/not-a-uuid"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("INVALID_PAYMENT_ID"))
        .andExpect(jsonPath("$.message").value("Invalid payment id"));
  }

  @Test
  void whenBankAuthorizesThenPaymentIsStoredAndCanBeRetrieved() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    String response = mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "gbp", 1050, "123")))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Request-ID", not(emptyString())))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.id").isNotEmpty())
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8877))
        .andExpect(jsonPath("$.expiryMonth").value(4))
        .andExpect(jsonPath("$.expiryYear").value(2030))
        .andExpect(jsonPath("$.currency").value("GBP"))
        .andExpect(jsonPath("$.amount").value(1050))
        .andExpect(content().string(not(containsString(VALID_CARD))))
        .andExpect(content().string(not(containsString("auth-code"))))
        .andReturn().getResponse().getContentAsString();

    String id = JsonPath.read(response, "$.id");
    assertThat(paymentsRepository.get(UUID.fromString(id)))
        .hasValueSatisfying(record -> assertThat(record.authorizationCode()).isEqualTo("auth-code"));
    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8877))
        .andExpect(content().string(not(containsString("auth-code"))));

    ArgumentCaptor<BankPaymentRequest> captor = ArgumentCaptor.forClass(BankPaymentRequest.class);
    verify(bankClient).authorize(captor.capture());
    assertThat(captor.getValue().cardNumber()).isEqualTo(VALID_CARD);
    assertThat(captor.getValue().expiryDate()).isEqualTo("04/2030");
    assertThat(captor.getValue().currency()).isEqualTo("GBP");
    assertThat(captor.getValue().amount()).isEqualTo(1050);
    assertThat(captor.getValue().cvv()).isEqualTo("123");
  }

  @Test
  void whenBankDeclinesThenDeclinedPaymentIsStored() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(false, ""));

    String response = mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body("2222405343248872", 12, 2030, "USD", 100, "1234")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Declined"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8872))
        .andReturn().getResponse().getContentAsString();

    String id = JsonPath.read(response, "$.id");
    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Declined"));
  }

  @Test
  void sameIdempotencyKeyReplaysFirstResponse() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));
    String body = body(VALID_CARD, 4, 2030, "GBP", 1050, "123");

    String first = mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-replay")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    String second = mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-replay")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();

    String firstId = JsonPath.read(first, "$.id");
    String secondId = JsonPath.read(second, "$.id");
    assertThat(secondId).isEqualTo(firstId);
    verify(bankClient, times(1)).authorize(any(BankPaymentRequest.class));
  }

  @Test
  void sameIdempotencyKeyWithDifferentBodyReturns409() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-conflict")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isOk());

    mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-conflict")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 200, "123")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    verify(bankClient, times(1)).authorize(any(BankPaymentRequest.class));
  }

  @Test
  void malformedIdempotencyKeyReturns400() throws Exception {
    mvc.perform(post("/payment")
            .header("Idempotency-Key", "bad key!")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("INVALID_IDEMPOTENCY_KEY"));

    verify(bankClient, never()).authorize(any(BankPaymentRequest.class));
  }

  @Test
  void concurrentSameKeyGets409WhileFirstRequestIsProcessing() throws Exception {
    CountDownLatch bankEntered = new CountDownLatch(1);
    CountDownLatch releaseBank = new CountDownLatch(1);
    when(bankClient.authorize(any(BankPaymentRequest.class))).thenAnswer(invocation -> {
      bankEntered.countDown();
      releaseBank.await(2, TimeUnit.SECONDS);
      return new BankPaymentResponse(true, "auth-code");
    });
    String body = body(VALID_CARD, 4, 2030, "GBP", 100, "123");

    CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> {
      try {
        return mvc.perform(post("/payment")
                .header("Idempotency-Key", "idem-409")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
      } catch (Exception ex) {
        throw new IllegalStateException(ex);
      }
    });

    assertThat(bankEntered.await(2, TimeUnit.SECONDS)).isTrue();
    mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-409")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_IN_PROGRESS"))
        .andExpect(jsonPath("$.statusUrl").doesNotExist());

    releaseBank.countDown();
    String firstBody = first.get(2, TimeUnit.SECONDS);
    String retry = mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-409")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    String firstId = JsonPath.read(firstBody, "$.id");
    String retryId = JsonPath.read(retry, "$.id");
    assertThat(retryId).isEqualTo(firstId);
    mvc.perform(get("/payment/" + firstId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"));
    verify(bankClient, times(1)).authorize(any(BankPaymentRequest.class));
  }

  @Test
  void bankFailureDoesNotPoisonIdempotencyKey() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenThrow(new BankUnavailableException("down"))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));
    String body = body(VALID_CARD, 4, 2030, "GBP", 100, "123");

    mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-retry")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("BANK_UNAVAILABLE"));

    mvc.perform(post("/payment")
            .header("Idempotency-Key", "idem-retry")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"));

    verify(bankClient, times(2)).authorize(any(BankPaymentRequest.class));
  }

  @ParameterizedTest
  @MethodSource("invalidBodies")
  void whenRequestIsInvalidThenPaymentIsRejectedWithoutCallingBank(String requestBody,
      String expectedError) throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(requestBody))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("PAYMENT_REJECTED"))
        .andExpect(jsonPath("$.message", containsString(expectedError)))
        .andExpect(content().string(not(containsString(VALID_CARD))));

    verify(bankClient, never()).authorize(any());
  }

  @Test
  void whenBankIsUnavailableThen503IsReturned() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenThrow(new BankUnavailableException("bank down"));

    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("BANK_UNAVAILABLE"))
        .andExpect(jsonPath("$.message")
            .value("Payment could not be processed, please retry later"));
  }

  @Test
  void whenBankSaysGatewayRequestIsInvalidThen400IsReturned() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class)))
        .thenThrow(new BankRequestInvalidException("missing expiry_date"));

    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("BANK_REQUEST_INVALID"))
        .andExpect(jsonPath("$.message").value("Bank rejected the request"));
  }

  private static Stream<Arguments> invalidBodies() {
    return Stream.of(
        Arguments.of(body("1234567890123", 4, 2030, "GBP", 100, "123"), "14 to 19"),
        Arguments.of(body("12345678901234567890", 4, 2030, "GBP", 100, "123"), "14 to 19"),
        Arguments.of(body("12345678901234a7", 4, 2030, "GBP", 100, "123"), "numeric"),
        Arguments.of(body(VALID_CARD, 0, 2030, "GBP", 100, "123"), "between 1 and 12"),
        Arguments.of(body(VALID_CARD, 13, 2030, "GBP", 100, "123"), "between 1 and 12"),
        Arguments.of(body(VALID_CARD, 1, 2020, "GBP", 100, "123"), "future"),
        Arguments.of(body(VALID_CARD, 4, 2030, "XYZ", 100, "123"), "Unsupported currency"),
        Arguments.of(body(VALID_CARD, 4, 2030, "GBP", 0, "123"), "positive integer"),
        Arguments.of(body(VALID_CARD, 4, 2030, "GBP", 100, "12"), "3 or 4")
    );
  }

  private static String body(String cardNumber, int month, int year, String currency,
      int amount, String cvv) {
    return """
        {
          "card_number": "%s",
          "expiry_month": %d,
          "expiry_year": %d,
          "currency": "%s",
          "amount": %d,
          "cvv": "%s"
        }
        """.formatted(cardNumber, month, year, currency, amount, cvv);
  }
}
