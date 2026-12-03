package com.checkout.payment.gateway.observability;

import com.checkout.payment.gateway.exception.BankException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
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
  static final String REJECTED = "payment.gateway.rejected";
  static final String NOT_FOUND = "payment.gateway.notfound";
  static final String STATUS_TAG = "status";
  static final String ERROR_TAG = "error";
  private static final String PROCESS_PAYMENT = "processPayment";

  private final MeterRegistry registry;
  private final Tracer tracer;

  public PaymentMetricsAspect(MeterRegistry registry, Tracer tracer) {
    this.registry = registry;
    this.tracer = tracer;
  }

  @Pointcut("execution(public * com.checkout.payment.gateway.service..*.*(..))")
  void serviceMethods() {}

  /**
   * One place for all business counters: the service sees every terminal result and every
   * exception, so the processor layer needs no metrics advice of its own.
   */
  @Around("serviceMethods()")
  public Object recordServiceCall(ProceedingJoinPoint joinPoint) throws Throwable {
    String method = joinPoint.getSignature().getName();
    try {
      Object result = joinPoint.proceed();
      if (result instanceof PostPaymentResponse payment) {
        String status = payment.getStatus() == null ? "unknown" : payment.getStatus().getName();
        tagCurrentSpan("payment.id", String.valueOf(payment.getId()));
        tagCurrentSpan("payment.status", status);
        // GET also returns a PostPaymentResponse; only creation is a payment outcome.
        if (PROCESS_PAYMENT.equals(method)) {
          registry.counter(OUTCOME, STATUS_TAG, status).increment();
        }
      }
      return result;
    } catch (PaymentRejectedException ex) {
      recordError(ex);
      registry.counter(REJECTED).increment();
      throw ex;
    } catch (EventProcessingException ex) {
      recordError(ex);
      registry.counter(NOT_FOUND).increment();
      throw ex;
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
