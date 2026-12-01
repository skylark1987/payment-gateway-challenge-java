package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Response returned by the acquiring bank simulator. */
public record BankPaymentResponse(
    boolean authorized,
    @JsonProperty("authorization_code") String authorizationCode) {
}
