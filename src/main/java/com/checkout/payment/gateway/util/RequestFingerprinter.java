package com.checkout.payment.gateway.util;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Canonical SHA-256 fingerprint of the payment request fields. Used only to detect a reused
 * Idempotency-Key with a different body; the raw PAN and CVV are never stored.
 *
 * <p>Two things this deliberately is not:
 * <ul>
 *   <li><b>Encryption</b>: hashing is one-way and has no key, so the PAN/CVV cannot be recovered
 *       from it. It only answers "is this retry carrying the same request?".</li>
 *   <li><b>A security control</b>: it is a conflict check. Full PAN and CVV are fed into the hash
 *       so they cannot change silently under the same key, but the hash itself is never logged.</li>
 * </ul>
 * Field order is fixed so two equivalent requests always produce the same digest.
 */
public final class RequestFingerprinter {

  private RequestFingerprinter() {
  }

  public static String fingerprint(PostPaymentRequest request) {
    String canonical = String.join("|",
        String.valueOf(request.getCardNumber()),
        String.valueOf(request.getExpiryMonth()),
        String.valueOf(request.getExpiryYear()),
        String.valueOf(request.getCurrency()),
        String.valueOf(request.getAmount()),
        String.valueOf(request.getCvv()));
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required for idempotency", ex);
    }
  }
}
