package com.checkout.payment.gateway.observability;

import com.checkout.payment.gateway.enums.PaymentStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Micrometer implementation of the metrics port. */
@Component
public class MicrometerPaymentMetrics implements PaymentMetrics {

  private static final String OUTCOME = "payment.gateway.outcome";
  private static final String PROCESSOR_CALL = "payment.gateway.processor.call";
  private static final String PROCESSOR_ERROR = "payment.gateway.processor.error";
  private static final String SERVICE_DURATION = "payment.gateway.service.duration";
  private static final String STATUS_TAG = "status";
  private static final String METHOD_TAG = "method";

  private final Counter rejected;
  private final Counter processorErrors;
  private final Counter notFound;
  private final Timer processorCalls;
  private final MeterRegistry registry;

  public MicrometerPaymentMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.rejected = registry.counter("payment.gateway.rejected");
    this.processorErrors = registry.counter(PROCESSOR_ERROR);
    this.notFound = registry.counter("payment.gateway.notfound");
    this.processorCalls = registry.timer(PROCESSOR_CALL);
  }

  @Override
  public void recordRejected() {
    rejected.increment();
  }

  @Override
  public void recordProcessorCall(Duration duration) {
    processorCalls.record(duration);
  }

  @Override
  public void recordProcessorError() {
    processorErrors.increment();
  }

  @Override
  public void recordOutcome(PaymentStatus status) {
    // Status is a tag, not one counter per status: a new PaymentStatus needs no change here (OCP).
    registry.counter(OUTCOME, STATUS_TAG, status.getName()).increment();
  }

  @Override
  public void recordServiceCall(String method, Duration duration) {
    registry.timer(SERVICE_DURATION, METHOD_TAG, method).record(duration);
  }

  @Override
  public void recordNotFound() {
    notFound.increment();
  }
}
