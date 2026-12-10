package com.checkout.payment.gateway.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Field-level encryption for cardholder data that must be kept at rest.
 *
 * <p>Why AES-GCM and not plain AES/CBC: GCM is authenticated encryption. The 128-bit tag is checked
 * during decryption, so a tampered ciphertext fails loudly instead of silently producing garbage.
 * Why a fresh nonce every time: reusing a nonce with the same key under GCM is catastrophic — it
 * leaks the XOR of the two plaintexts. The 12-byte nonce is random from {@link SecureRandom} and is
 * prepended to the ciphertext, so one self-contained Base64 string carries everything needed to
 * decrypt. That means no separate nonce column is required.
 *
 * <p>Scope note: this is single-key field encryption, which is enough for an in-memory exercise. A
 * production system would use envelope encryption (per-record data keys wrapped by a KEK in KMS)
 * so keys can be rotated without a full re-encryption, and would audit every decrypt. The key here
 * is externalised and never logged.
 */
@Component
public class CardDataCipher {

  private static final int NONCE_LENGTH_BYTES = 12;
  private static final int TAG_LENGTH_BITS = 128;
  private static final int KEY_LENGTH_BYTES = 32;

  private final SecretKeySpec secretKey;
  private final SecureRandom secureRandom = new SecureRandom();

  /**
   * @param encodedKey Base64-encoded 32-byte AES key, supplied by configuration / environment.
   *                   A key of the wrong length is rejected at startup (fail fast).
   */
  public CardDataCipher(@Value("${payment.card.encryption-key}") String encodedKey) {
    byte[] key = Base64.getDecoder().decode(encodedKey);
    if (key.length != KEY_LENGTH_BYTES) {
      throw new IllegalArgumentException("Card encryption key must decode to 32 bytes (AES-256)");
    }
    this.secretKey = new SecretKeySpec(key, "AES");
    Arrays.fill(key, (byte) 0); // do not keep a second copy of the raw key on the heap
  }

  /**
   * Encrypts one value. Same plaintext encrypts differently every call because of the fresh nonce.
   *
   * @return Base64(nonce || ciphertext-with-tag)
   */
  public String encrypt(String value) {
    try {
      byte[] nonce = new byte[NONCE_LENGTH_BYTES];
      secureRandom.nextBytes(nonce);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
      byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(
          ByteBuffer.allocate(nonce.length + ciphertext.length).put(nonce).put(ciphertext).array());
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to encrypt card data", ex);
    }
  }

  /**
   * Authenticates and restores a value. A wrong key or modified ciphertext throws — it never
   * returns partial plaintext.
   */
  public String decrypt(String encryptedValue) {
    try {
      byte[] payload = Base64.getDecoder().decode(encryptedValue);
      if (payload.length <= NONCE_LENGTH_BYTES) {
        throw new IllegalArgumentException("Encrypted card payload is incomplete");
      }
      byte[] nonce = Arrays.copyOfRange(payload, 0, NONCE_LENGTH_BYTES);
      byte[] ciphertext = Arrays.copyOfRange(payload, NONCE_LENGTH_BYTES, payload.length);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
      return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalStateException("Unable to decrypt card data", ex);
    }
  }
}
