package com.checkout.payment.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.AuthorizationResult;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.util.UUID;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Unit tests for the aspect advice themselves, invoked directly without an AOP proxy. */
@ExtendWith(MockitoExtension.class)
class PaymentMetricsAspectTest {

  @Mock
  private PaymentMetrics metrics;
  @Mock
  private ProceedingJoinPoint joinPoint;
  @Mock
  private Signature signature;
  @Mock
  private Tracer tracer;
  @Mock
  private Span span;

  private PaymentMetricsAspect aspect;

  @BeforeEach
  void setUp() {
    lenient().when(tracer.currentSpan()).thenReturn(span);
    aspect = new PaymentMetricsAspect(metrics, tracer);
  }

  @Test
  void recordsSuccessAndOutcomeWhenProcessorReturnsAuthorizationResult() throws Throwable {
    AuthorizationResult authorization = new AuthorizationResult(PaymentStatus.AUTHORIZED, "code");
    when(joinPoint.proceed()).thenReturn(authorization);

    Object result = aspect.recordProcessorCall(joinPoint);

    assertThat(result).isSameAs(authorization);
    verify(metrics).recordProcessorCall(any(Duration.class));
    verify(metrics).recordOutcome(PaymentStatus.AUTHORIZED);
    verify(metrics, never()).recordProcessorError();
    verify(span).tag("payment.status", "Authorized");
  }

  @Test
  void recordsFailureAndRethrowsWhenBankIsUnavailable() throws Throwable {
    BankUnavailableException failure = new BankUnavailableException("down");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordProcessorCall(joinPoint)).isSameAs(failure);

    verify(metrics).recordProcessorCall(any(Duration.class));
    verify(metrics).recordProcessorError();
    verify(metrics, never()).recordOutcome(any());
    verify(span).tag("processor.error", "BankUnavailableException");
  }

  @Test
  void recordsFailureAndRethrowsWhenBankRequestIsInvalid() throws Throwable {
    BankRequestInvalidException failure = new BankRequestInvalidException("bad bank request");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordProcessorCall(joinPoint)).isSameAs(failure);

    verify(metrics).recordProcessorCall(any(Duration.class));
    verify(metrics).recordProcessorError();
    verify(metrics, never()).recordOutcome(any());
    verify(span).tag("processor.error", "BankRequestInvalidException");
  }

  @Test
  void recordsProcessorCallButNotOutcomeForNonPaymentResult() throws Throwable {
    when(joinPoint.proceed()).thenReturn("other");

    aspect.recordProcessorCall(joinPoint);

    verify(metrics).recordProcessorCall(any(Duration.class));
    verify(metrics, never()).recordProcessorError();
    verify(metrics, never()).recordOutcome(any());
  }

  @Test
  void recordsServiceTimeTaggedByMethodName() throws Throwable {
    UUID id = UUID.randomUUID();
    PostPaymentResponse payment = new PostPaymentResponse();
    payment.setId(id);
    payment.setStatus(PaymentStatus.AUTHORIZED);
    when(joinPoint.getSignature()).thenReturn(signature);
    when(signature.getName()).thenReturn("processPayment");
    when(joinPoint.proceed()).thenReturn(payment);

    Object result = aspect.recordServiceCall(joinPoint);

    assertThat(result).isSameAs(payment);
    verify(metrics).recordServiceCall(eq("processPayment"), any(Duration.class));
    verify(span).tag("payment.id", id.toString());
    verify(span).tag("payment.status", "Authorized");
  }

  @Test
  void recordsServiceTimeEvenWhenUseCaseThrows() throws Throwable {
    IllegalStateException failure = new IllegalStateException("boom");
    when(joinPoint.getSignature()).thenReturn(signature);
    when(signature.getName()).thenReturn("processPayment");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    verify(metrics).recordServiceCall(eq("processPayment"), any(Duration.class));
    verify(span).tag("payment.error", "IllegalStateException");
  }

  @Test
  void recordsRejectedFromException() {
    aspect.recordRejected(new PaymentRejectedException("bad"));

    verify(metrics).recordRejected();
  }

  @Test
  void recordsNotFoundFromException() {
    aspect.recordNotFound(new EventProcessingException("Invalid ID"));

    verify(metrics).recordNotFound();
  }
}
