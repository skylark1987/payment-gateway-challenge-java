package com.checkout.payment.gateway.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Verifies stateless per-record retry delays. */
class RetryBackoffTest {

  private static final long BASE = 1000;
  private static final long MAX = 8000;

  @Test
  void delayForGrowsExponentiallyAndCaps() {
    RetryBackoff backoff = new RetryBackoff(BASE, MAX, 0, new Random(7));
    assertThat(backoff.delayFor(1)).isEqualTo(BASE);
    assertThat(backoff.delayFor(2)).isEqualTo(2000);
    assertThat(backoff.delayFor(3)).isEqualTo(4000);
    assertThat(backoff.delayFor(4)).isEqualTo(MAX);
    assertThat(backoff.delayFor(100)).isEqualTo(MAX);
  }

  @Test
  void grownDelayKeepsItsJitterBand() {
    RetryBackoff backoff = new RetryBackoff(BASE, MAX, 0.5, new Random(11));
    for (int i = 0; i < 100; i++) {
      assertThat(backoff.delayFor(3)).isBetween(2000L, 4000L);
    }
  }

  @Test
  void zeroJitterIsDeterministic() {
    RetryBackoff backoff = new RetryBackoff(BASE, MAX, 0, new Random(7));
    assertThat(backoff.delayFor(1)).isEqualTo(BASE);
    assertThat(backoff.delayFor(2)).isEqualTo(2000);
  }

  @Test
  void rejectsRetryNumberBelowOne() {
    RetryBackoff backoff = new RetryBackoff(BASE, MAX, 0.5, new Random(7));
    assertThatThrownBy(() -> backoff.delayFor(0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsInvalidConfiguration() {
    assertThatThrownBy(() -> new RetryBackoff(0, MAX, 0.5, new Random()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RetryBackoff(BASE, BASE - 1, 0.5, new Random()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RetryBackoff(BASE, MAX, 1.5, new Random()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
