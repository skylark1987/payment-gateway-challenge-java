package com.checkout.payment.gateway.observability;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService.PaymentOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import java.util.UUID;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.stereotype.Component;

/**
 * Records business outcomes and all service-layer errors, and adds non-sensitive span tags.
 * Latency and request volumes are already covered by Spring Boot's automatic http.server.requests
 * and http.client.requests meters, so this aspect only counts events the framework cannot infer.
 */
@Aspect
@Component
public class PaymentMetricsAspect {

  static final String OUTCOME = "payment.gateway.outcome";
  static final String ERROR = "payment.gateway.error";
  static final String STATUS_TAG = "status";
  static final String ERROR_TAG = "error";
  private static final String PROCESS_PAYMENT = "processPayment";

  private final MeterRegistry registry;
  private final Tracer tracer;

  public PaymentMetricsAspect(MeterRegistry registry, Tracer tracer) {
    this.registry = registry;
    this.tracer = tracer;
  }

  // Only the client-facing service is measured. PaymentGatewayProcessor is an internal
  // collaborator called from processPayment; weaving it too would double-count errors.
  @Pointcut("execution(public * com.checkout.payment.gateway.service.PaymentGatewayService.*(..))")
  void serviceMethods() {}

  /**
   * One place for all business counters: the service sees every terminal result and every
   * exception, so no other layer needs its own metrics advice.
   */
  @Around("serviceMethods()")
  public Object recordServiceCall(ProceedingJoinPoint joinPoint) throws Throwable {
    String method = joinPoint.getSignature().getName();
    try {
      Object result = joinPoint.proceed();
      // processPayment now returns PaymentOutcome, so unwrap it before reading the status.
      Object value = result instanceof PaymentOutcome outcome ? outcome.response() : result;
      PaymentStatus status = null;
      UUID id = null;
      if (value instanceof PostPaymentResponse payment) {
        status = payment.getStatus();
        id = payment.getId();
      } else if (value instanceof GetPaymentResponse payment) {
        status = payment.getStatus();
        id = payment.getId();
      }
      if (status != null || id != null) {
        String statusName = status == null ? "unknown" : status.getName();
        tagCurrentSpan("payment.id", String.valueOf(id));
        tagCurrentSpan("payment.status", statusName);
        // Only creation is a payment outcome; GET just retrieves a stored result.
        if (PROCESS_PAYMENT.equals(method)) {
          registry.counter(OUTCOME, STATUS_TAG, statusName).increment();
        }
      }
      return result;
    } catch (BankException ex) {
      tagCurrentSpan("processor.error", ex.getClass().getSimpleName());
      recordError(ex);
      throw ex;
    } catch (Throwable ex) {
      recordError(ex);
      throw ex;
    }
  }

  /** Counts every exception by type, so all errors are visible under one meter. */
  private void recordError(Throwable ex) {
    String error = ex.getClass().getSimpleName();
    tagCurrentSpan("payment.error", error);
    registry.counter(ERROR, ERROR_TAG, error).increment();
  }

  /** Adds low-cardinality business context to the active span without touching business code. */
  private void tagCurrentSpan(String key, String value) {
    if (tracer.currentSpan() != null) {
      tracer.currentSpan().tag(key, value);
    }
  }
}
