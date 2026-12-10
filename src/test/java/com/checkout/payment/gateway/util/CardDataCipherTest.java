package com.checkout.payment.gateway.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** Unit tests for the AES-GCM field cipher: round trip, nonce freshness and tamper detection. */
class CardDataCipherTest {

  private static final String KEY =
      Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(
          StandardCharsets.UTF_8));
  private static final String PAN = "2222405343248877";

  @Test
  void decryptsItsOwnCiphertext() {
    CardDataCipher cipher = new CardDataCipher(KEY);
    assertThat(cipher.decrypt(cipher.encrypt(PAN))).isEqualTo(PAN);
  }

  @Test
  void samePlaintextEncryptsDifferentlyEveryTime() {
    CardDataCipher cipher = new CardDataCipher(KEY);
    String first = cipher.encrypt(PAN);
    String second = cipher.encrypt(PAN);
    assertThat(first).isNotEqualTo(second);
    assertThat(cipher.decrypt(first)).isEqualTo(PAN);
    assertThat(cipher.decrypt(second)).isEqualTo(PAN);
  }

  @Test
  void rejectsTamperedCiphertext() {
    CardDataCipher cipher = new CardDataCipher(KEY);
    byte[] payload = Base64.getDecoder().decode(cipher.encrypt(PAN));
    payload[payload.length - 1] ^= 0x01; // flip a bit in the authentication tag
    String tampered = Base64.getEncoder().encodeToString(payload);

    assertThatThrownBy(() -> cipher.decrypt(tampered))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsCiphertextFromADifferentKey() {
    String otherKey = Base64.getEncoder().encodeToString(
        "abcdefghijklmnopqrstuvwxyz123456".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> new CardDataCipher(otherKey).decrypt(new CardDataCipher(KEY).encrypt(PAN)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsKeyThatIsNotAes256() {
    String shortKey = Base64.getEncoder().encodeToString("too-short".getBytes(
        StandardCharsets.UTF_8));
    assertThatThrownBy(() -> new CardDataCipher(shortKey))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
