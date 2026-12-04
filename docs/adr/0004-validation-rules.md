# 4. Ordered validation rules, first error wins, no Luhn check

- Status: Accepted
- Date: 2026-12-04

## Context

The challenge defines field-level validation for card number, expiry, currency, amount and CVV.
An invalid merchant request must be rejected before the bank is called, with a stable error
contract. The expiry rule needs a controllable clock for tests.

## Decision

Model each rule as a small `PaymentValidationRule` bean; `PaymentRequestValidator` runs them in a
fixed order and throws `PaymentRejectedException` on the first failure. The exception is mapped to
`400 PAYMENT_REJECTED` in `CommonExceptionHandler`. Card number and CVV stay `String` to preserve
leading zeros; expiry validation uses an injected `Clock`.

## Consequences

- Error messages are predictable and tests can pin each boundary independently.
- Adding a rule means adding one bean, without editing the validator (OCP).
- The full PAN is never stored or returned; only `cardNumberLastFour` reaches the public DTO.
- No Luhn checksum and no real card-network validation: neither is in the requirements, so adding
  them would be speculative complexity.

## Alternatives considered

- **Jakarta Bean Validation annotations**: concise, but scatters constraints across DTOs and makes
  the first-error ordering and custom messages harder to control. Rejected.
- **Luhn check**: a plausible extra rule, but out of scope for this assessment. Rejected.
