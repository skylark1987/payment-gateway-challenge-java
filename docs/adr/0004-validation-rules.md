# 4. Schema constraints plus ordered business rules, first error wins, no Luhn check

- Status: Accepted
- Date: 2026-12-04
- Updated: 2026-12-20

## Context

The challenge defines field-level validation for card number, expiry, currency, amount and CVV.
An invalid merchant request must be rejected before the bank is called, with a stable error
contract. The expiry rule needs a controllable clock for tests.

After the contract-first migration (ADR-0007), the generated `PostPaymentRequest` already carries
`@NotNull`, `@Pattern`, `@Min` and `@Max` derived from the OpenAPI spec. Keeping a second copy of
those checks in Java rule beans duplicated the contract and risked drift.

## Decision

Field shape/format is enforced **only** by the OpenAPI spec via generated bean-validation
annotations. `PaymentRequestValidator` runs those constraints first, maps violations back to the
published messages, and then runs the remaining `PaymentValidationRule` beans in a fixed order:
expiry is in the future, and currency is in the configured acquirer set (at most three codes,
each checked as a payable ISO 4217 entry via `CurrencySupport` at startup). The first error wins.
`PaymentRejectedException` is mapped to `400 PAYMENT_REJECTED` in `CommonExceptionHandler`.

Card number and CVV stay `String` to preserve leading zeros; expiry validation still uses an
injected `Clock`. The stable messages live in the validator, not on the rule classes, because the
schema constraints that trigger most of them are generated from the spec.

## Consequences

- Shape errors have one source of truth: the spec. Editing a pattern or bound in Java can no
  longer silently disagree with the published contract.
- Error messages remain predictable and tests can pin each boundary independently.
- Only two business rules remain as beans; adding another still means adding one bean without
  editing the validator (OCP).
- The full PAN is never stored or returned; only `cardNumberLastFour` reaches the public DTO.
- No Luhn checksum and no real card-network validation: neither is in the requirements, so adding
  them would be speculative complexity.

## Alternatives considered

- **Pure ordered Java rules for every field**: the original design. Rejected after contract-first
  because it duplicated every schema constraint and made the spec a second, stale copy.
- **Bean validation with its raw messages**: simpler, but would change the published error strings
  and lose the deterministic first-error field ordering. Rejected; the validator maps violations
  instead.
- **Luhn check**: a plausible extra rule, but out of scope for this assessment. Rejected.
