package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;

/**
 * Internal result of a processor authorization. Unlike {@link PostPaymentResponse}, it may carry
 * the bank's authorization code; it is never serialized to API clients.
 */
public record AuthorizationResult(PaymentStatus status, String authorizationCode) {
}
