package com.checkout.payment.gateway.worker;

import com.checkout.payment.gateway.processor.PaymentGatewayProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives the background retry of transiently failed payments. The worker is only a thin trigger:
 * all decisions (claim, rebuild, authorize, state transition) live in {@link PaymentGatewayProcessor},
 * so it can be invoked directly in tests. Disabled unless {@code payment.retry.enabled=true} so the
 * state machine is only moved by explicit calls in tests.
 *
 * <p>A plain {@code @Scheduled(fixedDelay)} is enough. {@code fixedDelay} waits for a pass to finish
 * before starting the countdown to the next one, so passes never overlap. The scan cadence is not
 * the retry schedule: each row's {@code next_retry_at} is the single scheduling source, so a busy
 * row cannot delay an unrelated one. The fixed poll interval is safe because the claim is a
 * conditional UPDATE and a row is only due once its own deadline has passed.
 */
@Component
@ConditionalOnProperty(name = "payment.retry.enabled", havingValue = "true")
public class PaymentRetryWorker {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentRetryWorker.class);

  private final PaymentGatewayProcessor processor;

  public PaymentRetryWorker(PaymentGatewayProcessor processor) {
    this.processor = processor;
  }

  /** Runs one retry pass every {@code payment.retry.interval-ms} after the previous pass finished. */
  @Scheduled(fixedDelayString = "${payment.retry.interval-ms:5000}")
  void runPass() {
    try {
      int attempted = processor.retryPendingPayments();
      if (attempted > 0) {
        LOG.info("payment.retry.pass attempted={}", attempted);
      }
    } catch (RuntimeException ex) {
      LOG.warn("payment.retry.pass_failed error={}", ex.getClass().getSimpleName());
    }
  }
}
