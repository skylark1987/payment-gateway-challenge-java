package com.checkout.payment.gateway.observability;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.time.Duration;

/**
 * Observability port. The aspect records business events without knowing whether metrics are
 * backed by Micrometer, logs, or another system.
 */
public interface PaymentMetrics {

  void recordRejected();

  /** Times one processor call, whether it succeeded or failed. */
  void recordProcessorCall(Duration duration);

  /** Counts a processor call that failed. */
  void recordProcessorError();

  /** Records only the result distribution; elapsed time belongs to the processor and service timers. */
  void recordOutcome(PaymentStatus status);

  /** Records end-to-end time of one application service method, tagged by method name. */
  void recordServiceCall(String method, Duration duration);

  void recordNotFound();
}
