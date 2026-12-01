package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Wire format expected by the acquiring bank simulator. */
public record BankPaymentRequest(
    @JsonProperty("card_number") String cardNumber,
    @JsonProperty("expiry_date") String expiryDate,
    @JsonProperty("currency") String currency,
    @JsonProperty("amount") int amount,
    @JsonProperty("cvv") String cvv) {
}
