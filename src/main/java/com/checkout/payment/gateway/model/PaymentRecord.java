package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

/**
 * Internal row model for a completed payment. It carries the bank's authorization code for
 * reconciliation, but the response mapper never copies it into either public DTO.
 *
 * <p>PAN and CVV are not part of this record either: both stay encrypted in the same H2 row as part
 * of the reservation snapshot, only for a background worker to rebuild a bank request. Normal reads
 * use the masked last four and never decrypt anything.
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
