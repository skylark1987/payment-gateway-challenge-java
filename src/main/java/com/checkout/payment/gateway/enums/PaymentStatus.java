package com.checkout.payment.gateway.enums;

import com.fasterxml.jackson.annotation.JsonValue;

public enum PaymentStatus {
  PROCESSING("Processing"),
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
}
