package com.checkout.payment.gateway.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Terminal outcomes of a payment. AUTHORIZED/DECLINED come from the bank's boolean answer;
 * REJECTED is set at the gateway boundary when validation fails, so no payment id is stored for it.
 * The wire value comes from {@link #getName()} via {@code @JsonValue}, not the enum constant name.
 */
public enum PaymentStatus {
  AUTHORIZED("Authorized"),
  DECLINED("Declined"),
  REJECTED("Rejected");

  private final String name;

  PaymentStatus(String name) {
    this.name = name;
  }

  /**
   * Maps the bank's boolean authorization result to a domain status.
   *
   * <p>The mapping lives on the enum itself (Information Expert), so no extra resolver Bean is
   * needed for a single ternary.
   */
  public static PaymentStatus fromAuthorized(boolean authorized) {
    return authorized ? AUTHORIZED : DECLINED;
  }

  @JsonValue
  public String getName() {
    return this.name;
  }

  /** Reads the wire value back when an idempotent response is restored from H2. */
  @JsonCreator
  public static PaymentStatus fromName(String value) {
    for (PaymentStatus status : values()) {
      if (status.name.equalsIgnoreCase(value)) {
        return status;
      }
    }
    throw new IllegalArgumentException("Unknown payment status: " + value);
  }
}
