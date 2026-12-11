# 5. 201 Created with Location and an optional Idempotency-Key

- Status: Accepted
- Date: 2026-12-04
- Updated: 2026-12-11

## Context

`POST /payment` creates a new payment resource: it generates a UUID, stores a `PaymentRecord` and
returns that id. `201 Created` plus `Location: /payment/{id}` was chosen for resource-creation
semantics. The challenge does not require idempotency, but a retry after a bank timeout could
otherwise create a second payment for the same shopper attempt. The first version used a
`ConcurrentHashMap` with two states and released every failed attempt; it could not tell a
retryable bank failure from a permanent one, and the bank had no key of its own to deduplicate on.

## Decision

Keep `201 Created` and `Location`, and accept an optional `Idempotency-Key` header. Generate the
payment id **before** calling the bank and send it as the bank's `Idempotency-Key` header on every
authorization. A client retry therefore reuses both the gateway id and the acquirer key, which
also covers the case where the bank processed a request but its response was lost.

The key is reserved before the bank call as a unique, nullable column on the H2 `payments` row —
the same row that will hold the payment result. That unique constraint is the atomic ownership
decision. The single `PaymentsRepository` persists this state machine:

- `PROCESSING`: key reserved, bank call in flight, no response yet.
- `COMPLETED`: the first successful `PostPaymentResponse` is stored as JSON and replayed verbatim.
- `RETRYABLE`: the attempt failed with anything not marked terminal. The original payment id is
  kept, and a retry with the same key and body moves the row back to `PROCESSING` with a conditional
  `UPDATE ... WHERE state = 'RETRYABLE'` so only one concurrent retry takes ownership.
- `FAILED`: a terminal failure — an exception implementing `NonRetryableFailure`, i.e. a 4XX client
  error (`PaymentRejectedException` validation `400`, `BankRequestInvalidException` bank `400`). The
  HTTP status, error code and message are stored as JSON; a retry with the same key and body replays
  that error through `ReplayedFailureException` without calling the bank.

Retryability is decided by exclusion: only 4XX errors are terminal, **everything else is retryable
by default**. This is deliberate: an unexpected `500` raised after the bank call (response mapping,
H2 write) must not be frozen as a final error, because the retry can reuse the same payment id and
still reach the bank's real answer. New terminal failure types only need to implement
`NonRetryableFailure`; transient ones need no marker at all.

A retry with a completed key returns that response with **`200 OK`**, not `201`: this request
created nothing, so it gets no `Location`. The service returns `PaymentOutcome(response, replayed)`;
the controller maps `replayed=false` to `201 + Location` and `replayed=true` to `200`. A retry while
the first attempt is still `PROCESSING` throws `IdempotencyInProgressException` → `409
IDEMPOTENCY_KEY_IN_PROGRESS` immediately.

The repository also stores a SHA-256 fingerprint of the six request fields, computed by
`RequestFingerprinter`. Reusing a key with a different body throws `IdempotencyConflictException` →
`409 IDEMPOTENCY_KEY_CONFLICT` in every state. The raw PAN and CVV are never stored; the hash is
only a conflict check, not a security control.

## Consequences

- A client that generates one key per shopper attempt (for example a checkout/order id) can retry
  safely through transient bank failures: the same payment id is sent to the bank again instead of
  creating a new authorization.
- A retry after a completed key is a local read from H2; the bank is not called again.
- Accidental key reuse with a different amount or card is visible as `IDEMPOTENCY_KEY_CONFLICT`.
- Crashing after the bank call but before `COMPLETED` leaves the key stuck in `PROCESSING`. That is
  the safe direction: retries get `409` rather than a second authorization. Production needs a
  lease or TTL plus a recovery job to resolve stuck attempts.
- H2 is embedded and in-memory, so state is per-process and lost on restart. A multi-instance
  deployment needs a shared database; the same primary-key insert and conditional state updates
  work there.
- Scoping keys per merchant is still out of scope: authentication is upstream of the service and no
  caller identity is stored on the payment.
- `payment.gateway.outcome` counts replayed responses too, because the aspect sees the same
  `processPayment` return value; it remains a count of API outcomes, not of bank authorizations.

## Alternatives considered

- **No idempotency key**: simplest and matches the template, but leaves the duplicate-payment risk
  after a bank timeout.
- **Cache response with `computeIfAbsent` in the service**: atomic per key and no duplicate bank
  call, but concurrent retries block until the bank answers and the "in flight" state is invisible
  to the caller. A persisted state machine expresses the lifecycle explicitly.
- **Two-state `ConcurrentHashMap`**: enough for completed replays, but a failed attempt had to
  forget its payment id, so a retry could authorize twice at the bank, and state was lost with the
  process.
- **Key only, no fingerprint**: even simpler, but a reused key silently returns a payment for
  different money, which is worse than a `409`.
- **PostgreSQL/Testcontainers**: realistic for production, but the challenge asks for an in-memory
  store; H2 gives the same transactional semantics with no Docker dependency in tests.
- **Hash the request body without a header**: no client change, but two legitimately separate
  payments with identical details would collapse into one.
