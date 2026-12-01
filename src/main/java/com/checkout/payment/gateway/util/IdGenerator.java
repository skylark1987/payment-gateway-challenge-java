package com.checkout.payment.gateway.util;

import java.util.UUID;

/** Port for generating payment identifiers, injectable so orchestration tests stay deterministic. */
public interface IdGenerator {

  UUID generate();
}
