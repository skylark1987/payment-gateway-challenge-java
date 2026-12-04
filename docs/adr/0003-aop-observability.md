# 3. Observability through AOP and Micrometer

- Status: Accepted
- Date: 2026-12-04

## Context

The submission should show observability without turning the service into a metrics/tracing
concern. Spring Boot already instruments MVC requests and `RestTemplate` calls, so latency and
volume need no custom code. What is missing are business counters and span tags tied to payment
outcomes and errors.

## Decision

Add `PaymentMetricsAspect` with package-level pointcuts around the service layer. It records
`payment.gateway.outcome{status}` and `payment.gateway.error{error}` via `MeterRegistry`, and adds
low-cardinality tags (`payment.id`, `payment.status`, `processor.error`, `payment.error`) to the
active span via Micrometer's `Tracer`.

## Consequences

- Business classes contain zero metrics or tracing code and stay easy to unit test.
- New service classes are instrumented automatically because the pointcut is package-based.
- AOP is implicit, so behaviour is pinned by `PaymentMetricsAspectTest`.
- Tags must stay non-sensitive: PAN, CVV and the bank authorization code are never recorded.

## Alternatives considered

- **Inline `MeterRegistry.counter(...)` calls in `PaymentGatewayService`**: simpler to read once,
  but duplicates instrumentation across services and couples business logic to metrics. Rejected.
