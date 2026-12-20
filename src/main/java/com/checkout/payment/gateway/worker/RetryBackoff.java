package com.checkout.payment.gateway.worker;

import java.util.Random;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stateless delay calculator for background retries.
 *
 * <p>The real retry schedule lives on each H2 row as {@code next_retry_at}: {@link #delayFor(int)}
 * computes it from the payment's {@code retry_count} with exponential growth capped at
 * {@code payment.retry.max-interval-ms}, so unrelated payments never slow each other down. There is
 * no global pass counter to grow or reset.
 *
 * <p>Equal jitter keeps half of the computed ceiling and randomizes the other half, so the delay
 * stays within {@code [ceiling/2, ceiling]}. The random half spreads rows that failed on the same
 * beat; the fixed half keeps the interval monotonically growing across retry levels. The worker's
 * own scan is a plain fixed delay and does not use this calculator.
 */
@Component
public class RetryBackoff {

  private final long baseMs;
  private final long maxMs;
  private final double jitterRatio;
  private final Random random;

  @Autowired
  public RetryBackoff(
      @Value("${payment.retry.interval-ms:5000}") long baseMs,
      @Value("${payment.retry.max-interval-ms:60000}") long maxMs,
      @Value("${payment.retry.jitter-ratio:0.5}") double jitterRatio) {
    this(baseMs, maxMs, jitterRatio, new Random());
  }

  /** Public for deterministic tests in other packages. */
  public RetryBackoff(long baseMs, long maxMs, double jitterRatio, Random random) {
    if (baseMs <= 0) {
      throw new IllegalArgumentException("payment.retry.interval-ms must be positive");
    }
    if (maxMs < baseMs) {
      throw new IllegalArgumentException("payment.retry.max-interval-ms must be >= interval-ms");
    }
    if (jitterRatio < 0 || jitterRatio > 1) {
      throw new IllegalArgumentException("payment.retry.jitter-ratio must be within [0, 1]");
    }
    this.baseMs = baseMs;
    this.maxMs = maxMs;
    this.jitterRatio = jitterRatio;
    this.random = random;
  }

  /**
   * Delay for a specific per-record retry number (1-based): the first retry uses the base ceiling,
   * the second doubles it, up to {@code payment.retry.max-interval-ms}. The result is stateless and
   * can be persisted as {@code next_retry_at}.
   */
  public long delayFor(int retryNumber) {
    if (retryNumber < 1) {
      throw new IllegalArgumentException("retryNumber must be >= 1");
    }
    return jitter(ceilingFor(retryNumber - 1));
  }

  private long ceilingFor(int level) {
    long value = baseMs;
    for (int i = 0; i < level && value < maxMs; i++) {
      value = Math.min(maxMs, value * 2);
    }
    return value;
  }

  private long jitter(long ceiling) {
    long half = (long) (ceiling * jitterRatio);
    return ceiling - half + (long) (random.nextDouble() * (half + 1));
  }
}
