package com.checkout.payment.gateway.mapper;

import com.checkout.payment.gateway.bank.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Translates the merchant-facing DTO into the wire format expected by the acquiring bank.
 *
 * <p>Kept separate from the processor so the two wire contracts (our snake_case API vs the bank's)
 * each have one owner. {@code Locale.ROOT} is used for the expiry string so formatting does not
 * depend on the machine's default locale.
 */
@Component
public class PaymentRequestMapper {

  public BankPaymentRequest toBankRequest(PostPaymentRequest request) {
    // Bank expects MM/YYYY; zero-pad the month so "4/2030" never reaches the acquirer.
    String expiryDate = String.format(Locale.ROOT, "%02d/%d",
        request.getExpiryMonth(), request.getExpiryYear());
    return new BankPaymentRequest(
        request.getCardNumber(),
        expiryDate,
        CurrencyNormalizer.normalize(request.getCurrency()),
        request.getAmount(),
        request.getCvv());
  }
}
