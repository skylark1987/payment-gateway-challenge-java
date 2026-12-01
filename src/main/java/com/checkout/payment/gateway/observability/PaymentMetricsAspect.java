package com.checkout.payment.gateway.observability;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.AfterThrowing;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.stereotype.Component;

/**
 * Cross-cutting metrics for the payment gateway. Pointcuts target packages, not individual
 * classes, so new services and processors are instrumented automatically. Business classes stay
 * free of metrics code and only depend on their own collaborators.
 */
@Aspect
@Component
public class PaymentMetricsAspect {

  private final PaymentMetrics metrics;
  private final Tracer tracer;

  public PaymentMetricsAspect(PaymentMetrics metrics, Tracer tracer) {
    this.metrics = metrics;
    this.tracer = tracer;
  }

  /** Every public processor method is a bank interaction. */
  @Pointcut("execution(public * com.checkout.payment.gateway.processor..*.*(..))")
  void processorMethods() {}

  /** Every public service method is an application use case. */
  @Pointcut("execution(public * com.checkout.payment.gateway.service..*.*(..))")
  void serviceMethods() {}

  /**
   * Times every processor call, successful or not. A processor returning an
   * {@link AuthorizationResult} represents a completed authorization, so it produces an outcome
   * count (without reusing the timer); a failed call additionally increments the processor error
   * counter.
   */
  @Around("processorMethods()")
  public Object recordProcessorCall(ProceedingJoinPoint joinPoint) throws Throwable {
    long startedAt = System.nanoTime();
    try {
      Object result = joinPoint.proceed();
      if (result instanceof AuthorizationResult authorization) {
        PaymentStatus status = authorization.status();
        tagCurrentSpan("payment.status", status.getName());
        metrics.recordOutcome(status);
      }
      return result;
    } catch (BankException ex) {
      tagCurrentSpan("processor.error", ex.getClass().getSimpleName());
      metrics.recordProcessorError();
      throw ex;
    } finally {
      metrics.recordProcessorCall(elapsedSince(startedAt));
    }
  }

  /**
   * Times the whole use case, including validation, authorization, response building and storage.
   * The method name is a tag so new service methods need no change here.
   */
  @Around("serviceMethods()")
  public Object recordServiceCall(ProceedingJoinPoint joinPoint) throws Throwable {
    long startedAt = System.nanoTime();
    try {
      Object result = joinPoint.proceed();
      if (result instanceof PostPaymentResponse payment) {
        tagCurrentSpan("payment.id", String.valueOf(payment.getId()));
        tagCurrentSpan("payment.status",
            payment.getStatus() == null ? "unknown" : payment.getStatus().getName());
      }
      return result;
    } catch (Throwable ex) {
      tagCurrentSpan("payment.error", ex.getClass().getSimpleName());
      throw ex;
    } finally {
      metrics.recordServiceCall(joinPoint.getSignature().getName(), elapsedSince(startedAt));
    }
  }

  @AfterThrowing(pointcut = "serviceMethods()", throwing = "ex")
  public void recordRejected(PaymentRejectedException ex) {
    metrics.recordRejected();
  }

  @AfterThrowing(pointcut = "serviceMethods()", throwing = "ex")
  public void recordNotFound(EventProcessingException ex) {
    metrics.recordNotFound();
  }

  /** Adds low-cardinality business context to the active span without touching business code. */
  private void tagCurrentSpan(String key, String value) {
    if (tracer.currentSpan() != null) {
      tracer.currentSpan().tag(key, value);
    }
  }

  private Duration elapsedSince(long startedAt) {
    return Duration.ofNanos(System.nanoTime() - startedAt);
  }
}
