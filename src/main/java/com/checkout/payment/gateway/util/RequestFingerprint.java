package com.checkout.payment.gateway.util;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Stable digest of the business fields of a payment request, used for idempotency conflict checks. */
public final class RequestFingerprint {

  private RequestFingerprint() {
  }

  public static String of(PostPaymentRequest request) {
    String canonical = String.join("|",
        emptyIfNull(request.getCardNumber()),
        String.valueOf(request.getExpiryMonth()),
        String.valueOf(request.getExpiryYear()),
        CurrencyNormalizer.normalize(emptyIfNull(request.getCurrency())),
        String.valueOf(request.getAmount()),
        emptyIfNull(request.getCvv()));
    return sha256(canonical.toUpperCase(Locale.ROOT));
  }

  private static String emptyIfNull(String value) {
    return value == null ? "" : value;
  }

  private static String sha256(String value) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is not available", ex);
    }
  }
}
