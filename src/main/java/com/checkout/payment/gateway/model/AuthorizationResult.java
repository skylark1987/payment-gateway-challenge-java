package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;

/**
 * Internal result of a processor authorization. Unlike {@link PostPaymentResponse}, it may carry
 * the bank's authorization code; it is never serialized to API clients.
 *
 * <p>A small immutable carrier keeps the bank adapter's output separate from what we persist and
 * what we expose: the service copies the code into {@link PaymentRecord} but the response factory
 * drops it.
 */
public record AuthorizationResult(PaymentStatus status, String authorizationCode) {
}
