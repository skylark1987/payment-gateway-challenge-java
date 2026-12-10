package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

/**
 * Internal, persisted representation of a payment. It carries the bank's authorization code for
 * reconciliation and support, while the public {@link PostPaymentResponse} deliberately omits it.
 *
 * <p>Which request fields are kept here, and why:
 * <ul>
 *   <li><b>Encrypted PAN</b> ({@code encryptedCardNumber}): the full card number is retained only as
 *       AES-GCM ciphertext, never plaintext. This is the smallest set that still allows a later
 *       reconciliation/dispute flow to identify the exact card; a wrong key or tampered value fails
 *       decryption rather than leaking data. The last four digits are also kept in the clear for
 *       display, so normal reads never need to decrypt anything.</li>
 *   <li><b>No CVV at all</b>: PCI DSS forbids storing sensitive authentication data after
 *       authorization, even encrypted. It is used for the bank call and then discarded — this is a
 *       hard line that field encryption does not relax.</li>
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
    String encryptedCardNumber,
    int expiryMonth,
    int expiryYear,
    String currency,
    int amount) {
}
