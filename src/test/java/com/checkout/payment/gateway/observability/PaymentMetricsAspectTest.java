package com.checkout.payment.gateway.observability;

import static com.checkout.payment.gateway.observability.PaymentMetricsAspect.ERROR;
import static com.checkout.payment.gateway.observability.PaymentMetricsAspect.ERROR_TAG;
import static com.checkout.payment.gateway.observability.PaymentMetricsAspect.OUTCOME;
import static com.checkout.payment.gateway.observability.PaymentMetricsAspect.STATUS_TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankRequestInvalidException;
import com.checkout.payment.gateway.model.GetPaymentResponse;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService.PaymentOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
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
  private ProceedingJoinPoint joinPoint;
  @Mock
  private Signature signature;
  @Mock
  private Tracer tracer;
  @Mock
  private Span span;

  private SimpleMeterRegistry registry;
  private PaymentMetricsAspect aspect;

  @BeforeEach
  void setUp() {
    lenient().when(tracer.currentSpan()).thenReturn(span);
    lenient().when(joinPoint.getSignature()).thenReturn(signature);
    lenient().when(signature.getName()).thenReturn("processPayment");
    registry = new SimpleMeterRegistry();
    aspect = new PaymentMetricsAspect(registry, tracer);
  }

  @Test
  void recordsOutcomeOnlyForProcessPayment() throws Throwable {
    UUID id = UUID.randomUUID();
    PostPaymentResponse payment = new PostPaymentResponse();
    payment.setId(id);
    payment.setStatus(PaymentStatus.AUTHORIZED);
    PaymentOutcome outcome = new PaymentOutcome(payment, false);
    when(joinPoint.proceed()).thenReturn(outcome);

    assertThat(aspect.recordServiceCall(joinPoint)).isSameAs(outcome);

    assertThat(registry.get(OUTCOME).tag(STATUS_TAG, "Authorized").counter().count()).isEqualTo(1);
    assertThat(registry.find(ERROR).counter()).isNull();
    verify(span).tag("payment.id", id.toString());
    verify(span).tag("payment.status", "Authorized");
  }

  @Test
  void recordsOutcomeForReplayedPaymentAsWell() throws Throwable {
    PostPaymentResponse payment = new PostPaymentResponse();
    payment.setId(UUID.randomUUID());
    payment.setStatus(PaymentStatus.DECLINED);
    when(joinPoint.proceed()).thenReturn(new PaymentOutcome(payment, true));

    aspect.recordServiceCall(joinPoint);

    assertThat(registry.get(OUTCOME).tag(STATUS_TAG, "Declined").counter().count()).isEqualTo(1);
  }

  @Test
  void doesNotRecordOutcomeForGetPayment() throws Throwable {
    UUID id = UUID.randomUUID();
    GetPaymentResponse payment = new GetPaymentResponse();
    payment.setId(id);
    payment.setStatus(PaymentStatus.DECLINED);
    when(signature.getName()).thenReturn("getPaymentById");
    when(joinPoint.proceed()).thenReturn(payment);

    assertThat(aspect.recordServiceCall(joinPoint)).isSameAs(payment);

    assertThat(registry.find(OUTCOME).counter()).isNull();
    assertThat(registry.find(ERROR).counter()).isNull();
    verify(span).tag("payment.id", id.toString());
    verify(span).tag("payment.status", "Declined");
  }

  @Test
  void ignoresResultsThatAreNotPayments() throws Throwable {
    when(joinPoint.proceed()).thenReturn("other");

    aspect.recordServiceCall(joinPoint);

    assertThat(registry.find(OUTCOME).counter()).isNull();
    assertThat(registry.find(ERROR).counter()).isNull();
  }

  @Test
  void recordsEveryBankErrorByExceptionType() throws Throwable {
    BankUnavailableException failure = new BankUnavailableException("down");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    assertThat(registry.get(ERROR).tag(ERROR_TAG, "BankUnavailableException")
        .counter().count()).isEqualTo(1);
    assertThat(registry.find(OUTCOME).counter()).isNull();
    verify(span).tag("processor.error", "BankUnavailableException");
    verify(span).tag("payment.error", "BankUnavailableException");
  }

  @Test
  void recordsInvalidBankRequestAsError() throws Throwable {
    BankRequestInvalidException failure = new BankRequestInvalidException("bad bank request");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    assertThat(registry.get(ERROR).tag(ERROR_TAG, "BankRequestInvalidException")
        .counter().count()).isEqualTo(1);
    assertThat(registry.find(OUTCOME).counter()).isNull();
    verify(span).tag("processor.error", "BankRequestInvalidException");
  }

  @Test
  void recordsUnexpectedFailureAsError() throws Throwable {
    IllegalStateException failure = new IllegalStateException("boom");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    assertThat(registry.get(ERROR).tag(ERROR_TAG, "IllegalStateException")
        .counter().count()).isEqualTo(1);
    verify(span).tag("payment.error", "IllegalStateException");
  }

  @Test
  void recordsValidationFailureAsError() throws Throwable {
    PaymentRejectedException failure = new PaymentRejectedException("bad");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    assertThat(registry.get(ERROR).tag(ERROR_TAG, "PaymentRejectedException")
        .counter().count()).isEqualTo(1);
    verify(span).tag("payment.error", "PaymentRejectedException");
  }

  @Test
  void recordsUnknownIdAsError() throws Throwable {
    EventProcessingException failure = new EventProcessingException("Invalid ID");
    when(joinPoint.proceed()).thenThrow(failure);

    assertThatThrownBy(() -> aspect.recordServiceCall(joinPoint)).isSameAs(failure);

    assertThat(registry.get(ERROR).tag(ERROR_TAG, "EventProcessingException")
        .counter().count()).isEqualTo(1);
    verify(span).tag("payment.error", "EventProcessingException");
  }
}
