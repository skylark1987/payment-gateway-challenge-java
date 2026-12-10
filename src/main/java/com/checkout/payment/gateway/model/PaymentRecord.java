package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

/**
 * Internal, persisted representation of a payment. It carries the bank's authorization code for
 * reconciliation and support, while the public {@link PostPaymentResponse} deliberately omits it.
 *
 * <p>Which request fields are kept here, and why:
 * <ul>
 *   <li><b>Last four only</b> for the card: enough for support to identify a payment, while the
 *       full PAN never enters storage (that would pull the whole system into PCI DSS scope).</li>
 *   <li><b>No CVV at all</b>: PCI DSS forbids storing sensitive authentication data after
 *       authorization, even encrypted. It is used for the bank call and then discarded.</li>
 *   <li><b>Expiry month/year</b> are kept because they are ordinary cardholder data useful for
 *       reconciliation, but they are never printed in logs or span tags — combined with the
 *       masked last four they add no troubleshooting value and only widen exposure.</li>
 *   <li><b>Currency/amount/status</b> are the business outcome and must be durable.</li>
 * </ul>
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
