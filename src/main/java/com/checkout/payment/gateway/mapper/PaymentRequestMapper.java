package com.checkout.payment.gateway.mapper;

import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.util.CurrencyNormalizer;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Translates the merchant-facing DTO into the wire format expected by the acquiring bank. */
@Component
public class PaymentRequestMapper {

  public BankPaymentRequest toBankRequest(PostPaymentRequest request) {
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
