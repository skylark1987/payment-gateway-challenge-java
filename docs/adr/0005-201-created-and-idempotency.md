# 5. 201 Created with Location and an optional Idempotency-Key

- Status: Accepted
- Date: 2026-12-04
- Updated: 2026-12-10

## Context

`POST /payment` creates a new payment resource: it generates a UUID, stores a `PaymentRecord` and
returns that id. `201 Created` plus `Location: /payment/{id}` was chosen for resource-creation
semantics. The original implementation deliberately had no idempotency key, so a retry after a bank
timeout could create a second payment for the same shopper attempt. The challenge does not require
idempotency, but the fix is small and it is a natural interview talking point.

## Decision

Keep `201 Created` and `Location`, and accept an optional `Idempotency-Key` header. The key is
reserved in `IdempotencyRepository` **before** the bank call, because a check-then-act cache alone
does not document ownership: a caller that has received the request but has not produced a response
still owns the attempt. `putIfAbsent` makes exactly one caller the owner of a key.

The reservation has two states:

- `PROCESSING`: key reserved, bank call in flight, no response yet.
- `COMPLETED`: the first successful `PostPaymentResponse` is stored.

A retry with a completed key returns that response verbatim (same id and status) with **`200 OK`**,
not `201`: this request created nothing, so it should not claim a new resource or a `Location`. The
service returns a `PaymentOutcome(response, replayed)` record; the controller maps `replayed=false`
to `201 + Location` and `replayed=true` to `200`. This follows the common idempotency convention
(first call 201, replays 200) while keeping the response body identical. A retry with a
key still in `PROCESSING` throws `IdempotencyInProgressException` → `409 IDEMPOTENCY_KEY_IN_PROGRESS`,
so the caller does not hold a thread waiting for the bank and the bank is never called twice. On any
failure (validation, bank `400`/`503`, unexpected exception) the key is released so the same key can
be retried. Requests without the header behave exactly as before.

The repository also stores a SHA-256 fingerprint of the six request fields in a fixed order,
computed by the `RequestFingerprinter` util.
Reusing a key with a different body throws `IdempotencyConflictException` → `409
IDEMPOTENCY_KEY_CONFLICT` instead of silently returning the wrong payment. The raw PAN and CVV are
never stored; the hash is only a conflict check, not a security control.

## Consequences

- A client that generates one key per shopper attempt (for example a checkout/order id) can retry
  safely: an immediate `409 IDEMPOTENCY_KEY_IN_PROGRESS` means "still running, retry shortly", not
  a declined payment.
- Accidental key reuse with a different amount or card is visible as `IDEMPOTENCY_KEY_CONFLICT`.
- Crashing after the bank call but before `COMPLETED` leaves the key stuck in `PROCESSING`. That is
  the safe direction: retries get `409` rather than a second authorization. Production needs a lease
  or TTL plus a recovery job to resolve stuck attempts.
- The repository is process-local and unbounded. Across instances an atomic `INSERT ... ON CONFLICT`
  on the key is needed; an in-process map alone cannot prevent double authorization when retries
  are load-balanced to different nodes.
- Scoping keys per merchant is still out of scope: authentication is upstream of the service and no
  caller identity is stored on the payment.
- `payment.gateway.outcome` counts replayed responses too, because the aspect sees the same
  `processPayment` return value; it remains a count of API outcomes, not of bank authorizations.

## Alternatives considered

- **No idempotency key**: simplest and matches the template, but leaves the duplicate-payment risk
  after a bank timeout.
- **Cache response with `computeIfAbsent` in the service**: atomic per key and no duplicate bank
  call, but concurrent retries block until the bank answers and the "in flight" state is invisible
  to the caller. A reserving state machine expresses the lifecycle explicitly.
- **Key only, no fingerprint**: even simpler, but a reused key silently returns a payment for
  different money, which is worse than a `409`.
- **Required key with a persisted store and TTL**: the right production design, but it adds a
  database beyond this assessment.
- **Hash the request body without a header**: no client change, but two legitimately separate
  payments with identical details would collapse into one.
