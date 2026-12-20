package com.checkout.payment.gateway.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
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
import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.bank.model.BankPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import com.checkout.payment.gateway.util.CardDataCipher;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentGatewayControllerTest {

  private static final String VALID_CARD = "2222405343248877";

  @Autowired
  private MockMvc mvc;

  @Autowired
  private PaymentsRepository paymentsRepository;

  @Autowired
  private CardDataCipher cardDataCipher;

  @Autowired
  private PaymentGatewayProcessor processor;

  @Autowired
  private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

  @MockBean
  private BankClient bankClient;

  // The H2 instance is shared across tests in this class; each test needs a clean slate so a
  // RETRYABLE row left by one test cannot be claimed by another test's worker pass.
  @BeforeEach
  void clearPayments() {
    jdbcTemplate.update("DELETE FROM payments");
  }

  @Test
  void whenPaymentWithIdExistThenCorrectPaymentIsReturned() throws Exception {
    String key = UUID.randomUUID().toString();
    UUID id = paymentsRepository.begin(key, "fingerprint",
        new PaymentsRepository.RequestSnapshot(
            cardDataCipher.encrypt(VALID_CARD), "cipher-cvv", 4321, 12, 2030, "USD", 10)).paymentId();

    PaymentRecord record = new PaymentRecord(
        id, PaymentStatus.AUTHORIZED, "auth-code", 4321, 12, 2030, "USD", 10);
    paymentsRepository.complete(key, record);

    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(4321))
        .andExpect(jsonPath("$.expiryMonth").value(12))
        .andExpect(jsonPath("$.expiryYear").value(2030))
        .andExpect(jsonPath("$.currency").value("USD"))
        .andExpect(jsonPath("$.amount").value(10))
        .andExpect(content().string(not(containsString("auth-code"))));
  }

  @Test
  void whenPaymentIsStillPendingThenGetReturnsPendingStatus() throws Exception {
    UUID id = paymentsRepository.begin(UUID.randomUUID().toString(), "fingerprint",
        new PaymentsRepository.RequestSnapshot(
            cardDataCipher.encrypt(VALID_CARD), "cipher-cvv", 8877, 12, 2030, "USD", 10))
        .paymentId();

    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(id.toString()))
        .andExpect(jsonPath("$.status").value("Pending"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8877))
        .andExpect(jsonPath("$.amount").value(10));
  }

  @Test
  void whenPaymentWithIdDoesNotExistThen404IsReturned() throws Exception {
    mvc.perform(get("/payment/" + UUID.randomUUID()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("PAYMENT_NOT_FOUND"))
        .andExpect(jsonPath("$.message").value("Payment not found"));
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
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    String response = mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "gbp", 1050, "123")))
        .andExpect(status().isCreated())
        .andExpect(header().string("Location", matchesPattern("http://localhost/payment/[0-9a-f-]+")))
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
    String storedAuthCode = jdbcTemplate.queryForObject(
        "SELECT authorization_code FROM payments WHERE id = ?", String.class, id);
    assertThat(storedAuthCode).isEqualTo("auth-code");
    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8877))
        .andExpect(content().string(not(containsString("auth-code"))));

    ArgumentCaptor<BankPaymentRequest> captor = ArgumentCaptor.forClass(BankPaymentRequest.class);
    ArgumentCaptor<String> bankKey = ArgumentCaptor.forClass(String.class);
    verify(bankClient).authorize(captor.capture(), bankKey.capture());
    // The bank receives our payment id as its idempotency key on every authorization.
    assertThat(bankKey.getValue()).isEqualTo(id);
    assertThat(captor.getValue().getCardNumber()).isEqualTo(VALID_CARD);
    assertThat(captor.getValue().getExpiryDate()).isEqualTo("04/2030");
    assertThat(captor.getValue().getCurrency()).isEqualTo("GBP");
    assertThat(captor.getValue().getAmount()).isEqualTo(1050);
    assertThat(captor.getValue().getCvv()).isEqualTo("123");
  }

  @Test
  void sameIdempotencyKeyReplaysFirstResponseWithoutCallingBankAgain() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));
    String key = UUID.randomUUID().toString();

    String first = postWithKey(key)
        .andExpect(status().isCreated())
        .andReturn().getResponse().getContentAsString();
    String firstId = JsonPath.read(first, "$.id");
    postWithKey(key)
        .andExpect(status().isOk()) // replay of a completed key is 200, nothing was created
        .andExpect(header().doesNotExist("Location"))
        .andExpect(jsonPath("$.id").value(firstId))
        .andExpect(jsonPath("$.status").value("Authorized"));

    verify(bankClient, times(1)).authorize(any(), anyString());
  }

  @Test
  void sameKeyWithDifferentBodyReturns409WithoutAnotherBankCall() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));
    String key = UUID.randomUUID().toString();

    postWithKey(key, body(VALID_CARD, 4, 2030, "GBP", 1050, "123"))
        .andExpect(status().isCreated());
    postWithKey(key, body(VALID_CARD, 4, 2030, "GBP", 2000, "123"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_CONFLICT"));

    verify(bankClient, times(1)).authorize(any(), anyString());
  }

  @Test
  void keyStillBeingProcessedReturns409InsteadOfCallingBankAgain() throws Exception {
    String key = UUID.randomUUID().toString();
    CountDownLatch bankEntered = new CountDownLatch(1);
    CountDownLatch releaseBank = new CountDownLatch(1);
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString())).thenAnswer(invocation -> {
      bankEntered.countDown();
      releaseBank.await(5, TimeUnit.SECONDS);
      return new BankPaymentResponse(true, "auth-code");
    });

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<MvcResult> first = pool.submit(() -> postWithKey(key).andReturn());
      assertThat(bankEntered.await(5, TimeUnit.SECONDS)).isTrue();

      postWithKey(key)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_IN_PROGRESS"));

      releaseBank.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
    } finally {
      releaseBank.countDown();
      pool.shutdownNow();
    }
    verify(bankClient, times(1)).authorize(any(), anyString());
  }

  @Test
  void differentKeysCreateSeparatePayments() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    String first = postWithKey(UUID.randomUUID().toString())
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    String second = postWithKey(UUID.randomUUID().toString())
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

    String firstId = JsonPath.read(first, "$.id");
    assertThat((String) JsonPath.read(second, "$.id")).isNotEqualTo(firstId);
    verify(bankClient, times(2)).authorize(any(), anyString());
  }

  @Test
  void missingOrBlankIdempotencyKeyReturns400WithoutCallingBank() throws Exception {
    mvc.perform(post("/payment")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 1050, "123")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
    mvc.perform(post("/payment")
            .header("Idempotency-Key", "  ")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 1050, "123")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));

    verifyNoInteractions(bankClient);
  }

  @Test
  void retryAfterBankUnavailableReusesThePaymentIdAsBankKey() throws Exception {
    String key = UUID.randomUUID().toString();
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenThrow(new BankUnavailableException("bank down"))
        .thenReturn(new BankPaymentResponse(true, "auth-code"));

    postWithKey(key)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("BANK_UNAVAILABLE"));
    // A client retry of a retryable key gets 409; only the worker claims it.
    postWithKey(key)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_IN_PROGRESS"));
    processor.retryPendingPayments(Instant.now().plusSeconds(300));
    String replayed = postWithKey(key)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Authorized")) // replay, no third bank call
        .andReturn().getResponse().getContentAsString();

    ArgumentCaptor<String> bankKeys = ArgumentCaptor.forClass(String.class);
    verify(bankClient, times(2)).authorize(any(), bankKeys.capture());
    assertThat(bankKeys.getAllValues().get(0)).isEqualTo(bankKeys.getAllValues().get(1));
    assertThat(bankKeys.getAllValues().get(1)).isEqualTo(JsonPath.read(replayed, "$.id"));
  }

  @Test
  void whenBankDeclinesThenDeclinedPaymentIsStored() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenReturn(new BankPaymentResponse(false, ""));

    String response = mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body("2222405343248872", 12, 2030, "USD", 100, "1234")))
        .andExpect(status().isCreated())
        .andExpect(header().string("Location", matchesPattern("http://localhost/payment/[0-9a-f-]+")))
        .andExpect(jsonPath("$.status").value("Declined"))
        .andExpect(jsonPath("$.cardNumberLastFour").value(8872))
        .andReturn().getResponse().getContentAsString();

    String id = JsonPath.read(response, "$.id");
    mvc.perform(get("/payment/" + id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("Declined"));
  }

  @ParameterizedTest
  @MethodSource("invalidBodies")
  void whenRequestIsInvalidThenPaymentIsRejectedWithoutCallingBank(String requestBody,
      String expectedError) throws Exception {
    mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(requestBody))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("PAYMENT_REJECTED"))
        .andExpect(jsonPath("$.message", containsString(expectedError)))
        .andExpect(content().string(not(containsString(VALID_CARD))));

    verify(bankClient, never()).authorize(any(), anyString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"10.50", "\"1050\""})
  void whenAmountIsNotAnIntegerThenMalformedRequestIsReturned(String amount) throws Exception {
    String requestBody = """
        {
          "card_number": "%s",
          "expiry_month": 4,
          "expiry_year": 2030,
          "currency": "GBP",
          "amount": %s,
          "cvv": "123"
        }
        """.formatted(VALID_CARD, amount);

    mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(requestBody))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"));

    verify(bankClient, never()).authorize(any(), anyString());
  }

  @Test
  void whenBankIsUnavailableThen503IsReturned() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenThrow(new BankUnavailableException("bank down"));

    mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("BANK_UNAVAILABLE"))
        .andExpect(jsonPath("$.message")
            .value("Payment could not be processed, please retry later"));
  }

  @Test
  void whenBankSaysGatewayRequestIsInvalidThen400IsReturned() throws Exception {
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenThrow(new BankRequestInvalidException("missing expiry_date"));

    mvc.perform(post("/payment")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(VALID_CARD, 4, 2030, "GBP", 100, "123")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("BANK_REQUEST_INVALID"))
        .andExpect(jsonPath("$.message").value("Bank rejected the request"));
  }

  @Test
  void retryOfATerminalFailureReplaysTheSameErrorWithoutCallingTheBankAgain() throws Exception {
    String key = UUID.randomUUID().toString();
    when(bankClient.authorize(any(BankPaymentRequest.class), anyString()))
        .thenThrow(new BankRequestInvalidException("missing expiry_date"));

    postWithKey(key)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("BANK_REQUEST_INVALID"))
        .andExpect(jsonPath("$.message").value("Bank rejected the request"));
    postWithKey(key)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("BANK_REQUEST_INVALID"))
        .andExpect(jsonPath("$.message").value("Bank rejected the request"));

    verify(bankClient, times(1)).authorize(any(), anyString());
  }

  private static Stream<Arguments> invalidBodies() {
    return Stream.of(
        Arguments.of("""
            {
              "expiry_month": 4,
              "expiry_year": 2030,
              "currency": "GBP",
              "amount": 100,
              "cvv": "123"
            }
            """, "14 to 19"),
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

  private ResultActions postWithKey(String idempotencyKey) throws Exception {
    return postWithKey(idempotencyKey, body(VALID_CARD, 4, 2030, "GBP", 1050, "123"));
  }

  private ResultActions postWithKey(String idempotencyKey, String requestBody) throws Exception {
    return mvc.perform(post("/payment")
        .header("Idempotency-Key", idempotencyKey)
        .contentType(MediaType.APPLICATION_JSON)
        .content(requestBody));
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
