package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

/**
 * Internal, persisted representation of a payment. It carries the bank's authorization code for
 * reconciliation and support, while the public {@link PostPaymentResponse} deliberately omits it.
 */
public record PaymentRecord(
    UUID id,
    PaymentStatus status,
    String authorizationCode,
    int cardNumberLastFour,
    int expiryMonth,
    int expiryYear,
    String currency,
    int amount) {
}
