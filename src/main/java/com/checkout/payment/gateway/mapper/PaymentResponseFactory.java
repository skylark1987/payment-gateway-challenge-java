package com.checkout.payment.gateway.mapper;

import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PaymentRecord;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import org.springframework.stereotype.Component;

/**
 * Maps the internal {@link PaymentRecord} to public DTOs. Field-by-field copying is intentional: a
 * new internal field such as the authorization code cannot silently leak through the API.
 */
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

  public GetPaymentResponse toGetResponse(PaymentRecord record) {
    GetPaymentResponse response = new GetPaymentResponse();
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
