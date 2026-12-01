package com.checkout.payment.gateway.mapper;

import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import org.springframework.stereotype.Component;

/** Maps an internal payment record to the public response, keeping internal fields out of it. */
@Component
public class PaymentResponseFactory {

  public PostPaymentResponse toResponse(PaymentRecord record) {
    PostPaymentResponse response = new PostPaymentResponse();
    response.setId(record.id());
    response.setStatus(record.status());
    response.setCardNumberLastFour(record.cardNumberLastFour());
    response.setExpiryMonth(record.expiryMonth());
    response.setExpiryYear(record.expiryYear());
    response.setCurrency(record.currency());
    response.setAmount(record.amount());
    return response;
  }
}
