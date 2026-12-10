package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Wire format expected by the acquiring bank simulator.
 *
 * <p>A record keeps the five-field contract compact and immutable; the explicit
 * {@code @JsonProperty} names fix the snake_case keys so they do not depend on a naming strategy
 * configured elsewhere. Holds the full PAN and CVV in memory only for the duration of the call.
 */
public record BankPaymentRequest(
    @JsonProperty("card_number") String cardNumber,
    @JsonProperty("expiry_date") String expiryDate,
    @JsonProperty("currency") String currency,
    @JsonProperty("amount") int amount,
    @JsonProperty("cvv") String cvv) {
}
