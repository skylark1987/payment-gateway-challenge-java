package com.checkout.payment.gateway.util;

import java.util.UUID;

/** Production identifier generator. */
public class UuidIdGenerator implements IdGenerator {

  @Override
  public UUID generate() {
    return UUID.randomUUID();
  }
}
