package com.checkout.payment.gateway.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.configuration.PaymentProperties;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentRequestValidatorTest {

  private final PaymentRequestValidator validator = new PaymentRequestValidator(
      beanValidator(),
      List.of(
          new ExpiryRule(Clock.systemUTC()),
          new CurrencyRule(new PaymentProperties(List.of("EUR", "GBP", "USD")))));

  private static Validator beanValidator() {
    return Validation.buildDefaultValidatorFactory().getValidator();
  }

  @Test
  void acceptsValidRequest() {
    assertThat(validator.validate(validRequest())).isEmpty();
  }

  @Test
  void whenRequestIsNullThenErrorIsReturned() {
    assertThat(validator.validate(null)).contains("Payment request is required");
  }

  @Test
  void validatesCardNumberLengthAndCharacters() {
    assertThat(validator.validate(requestWithCard("12345678901234"))).isEmpty();
    assertThat(validator.validate(requestWithCard("1234567890123456789"))).isEmpty();
    assertThat(validator.validate(requestWithCard("1234567890123")))
        .contains("Card number must contain 14 to 19 numeric characters");
    assertThat(validator.validate(requestWithCard("12345678901234567890")))
        .contains("Card number must contain 14 to 19 numeric characters");
    assertThat(validator.validate(requestWithCard("12345678901234a7")))
        .contains("Card number must contain 14 to 19 numeric characters");
    assertThat(validator.validate(requestWithCard(null)))
        .contains("Card number must contain 14 to 19 numeric characters");
  }

  @Test
  void validatesExpiryMonthYearAndCombination() {
    YearMonth nextYear = YearMonth.now().plusYears(1);

    assertThat(validator.validate(requestWithExpiry(nextYear.getMonthValue(),
        nextYear.getYear()))).isEmpty();
    assertThat(validator.validate(requestWithExpiry(1, 2020)))
        .contains("Expiry month/year must be in the future");
    YearMonth pastMonth = YearMonth.now().minusMonths(1);
    assertThat(validator.validate(requestWithExpiry(pastMonth.getMonthValue(),
        pastMonth.getYear()))).contains("Expiry month/year must be in the future");
    assertThat(validator.validate(requestWithExpiry(0, nextYear.getYear())))
        .contains("Expiry month must be between 1 and 12");
    assertThat(validator.validate(requestWithExpiry(13, nextYear.getYear())))
        .contains("Expiry month must be between 1 and 12");
    assertThat(validator.validate(requestWithExpiry(1, 0)))
        .contains("Expiry year is required");
  }

  @Test
  void validatesCurrencyAgainstThreeConfiguredCodes() {
    assertThat(validator.validate(requestWithCurrency(" gbp "))).isEmpty();
    assertThat(validator.validate(requestWithCurrency("gbp"))).isEmpty();
    assertThat(validator.validate(requestWithCurrency("XYZ")))
        .contains("Unsupported currency; supported codes are EUR, GBP, USD");
    assertThat(validator.validate(requestWithCurrency("JPY")))
        .contains("Unsupported currency; supported codes are EUR, GBP, USD");
    assertThat(validator.validate(requestWithCurrency("POUND")))
        .contains("Currency must be a 3-letter ISO currency code");
    assertThat(validator.validate(requestWithCurrency(null)))
        .contains("Currency must be a 3-letter ISO currency code");
  }

  @Test
  void validatesAmountAndCvv() {
    PostPaymentRequest request = validRequest();
    request.setAmount(1);
    request.setCvv("1234");
    assertThat(validator.validate(request)).isEmpty();

    request.setAmount(0);
    assertThat(validator.validate(request))
        .contains("Amount must be a positive integer in the minor currency unit");
    request.setAmount(-5);
    assertThat(validator.validate(request))
        .contains("Amount must be a positive integer in the minor currency unit");

    request.setAmount(100);
    request.setCvv("12");
    assertThat(validator.validate(request)).contains("CVV must contain 3 or 4 numeric characters");
    request.setCvv("12345");
    assertThat(validator.validate(request)).contains("CVV must contain 3 or 4 numeric characters");
    request.setCvv("12a");
    assertThat(validator.validate(request)).contains("CVV must contain 3 or 4 numeric characters");
    request.setCvv(null);
    assertThat(validator.validate(request)).contains("CVV must contain 3 or 4 numeric characters");
  }

  @Test
  void returnsFirstErrorForEmptyRequest() {
    assertThat(validator.validate(new PostPaymentRequest()))
        .contains("Card number must contain 14 to 19 numeric characters");
  }

  private PostPaymentRequest validRequest() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber("2222405343248877");
    request.setExpiryMonth(4);
    request.setExpiryYear(YearMonth.now().plusYears(1).getYear());
    request.setCurrency("GBP");
    request.setAmount(100);
    request.setCvv("123");
    return request;
  }

  private PostPaymentRequest requestWithCard(String cardNumber) {
    PostPaymentRequest request = validRequest();
    request.setCardNumber(cardNumber);
    return request;
  }

  private PostPaymentRequest requestWithExpiry(int month, int year) {
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(month);
    request.setExpiryYear(year);
    return request;
  }

  private PostPaymentRequest requestWithCurrency(String currency) {
    PostPaymentRequest request = validRequest();
    request.setCurrency(currency);
    return request;
  }
}
