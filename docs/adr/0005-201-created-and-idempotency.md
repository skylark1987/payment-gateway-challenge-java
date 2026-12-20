# 5. 201 Created with Location and a mandatory Idempotency-Key

- Status: Accepted
- Date: 2026-12-04
- Updated: 2026-12-11

## Context

`POST /payment` creates a new payment resource: the repository generates a UUID, stores a
`PaymentRecord` and returns that id. `201 Created` plus `Location: /payment/{id}` was chosen for resource-creation
semantics. The challenge does not require idempotency, but a retry after a bank timeout could
otherwise create a second payment for the same shopper attempt. The first version used a
`ConcurrentHashMap` with two states and released every failed attempt; it could not tell a
retryable bank failure from a permanent one, and the bank had no key of its own to deduplicate on.

## Decision

Keep `201 Created` and `Location`, and require an `Idempotency-Key` header on every payment. A
missing or blank key is rejected with `400 IDEMPOTENCY_KEY_REQUIRED` before any state is reserved —
an unkeyed request cannot be deduplicated or recovered, so it is not accepted. Generate the payment
id **before** calling the bank and send it as the bank's `Idempotency-Key` header on every
authorization. A client retry therefore reuses both the gateway id and the acquirer key, which also
covers the case where the bank processed a request but its response was lost.

The key is reserved before the bank call as a unique, non-null column on the H2 `payments` row —
the same row that will hold the payment result. That unique constraint is the atomic ownership
decision. The single `PaymentsRepository` persists this state machine:

- `PROCESSING`: key reserved, bank call in flight, no response yet.
- `COMPLETED`: the payment columns are stored; a later request rebuilds the `PaymentRecord` and the
  service maps it back to the public response. No response DTO is persisted.
- `RETRYABLE`: the attempt failed with anything not marked terminal. The original payment id is
  kept. The background worker is the only actor that moves the row back to `PROCESSING`, via a
  conditional `UPDATE ... WHERE state = 'RETRYABLE'`. Client retries never claim the row: they get
  `409 IDEMPOTENCY_KEY_IN_PROGRESS` and come back after the worker has finished. This removes the
  client/worker race entirely — each row has a single contender (the worker), so the conditional
  update only has to arbitrate between concurrent worker passes.
- `FAILED`: a terminal failure — an exception implementing `NonRetryableFailure`, i.e. a 4XX client
  error (`PaymentRejectedException` validation `400`, `BankRequestInvalidException` bank `400`). The
  only the `ErrorCode` name is stored; a retry with the same key and body throws
  `ReplayedFailureException` and the web layer renders the code's default `400` response without
  calling the bank. The original validation text is not retained.

Retryability is decided by exclusion: only 4XX errors are terminal, **everything else is retryable
by default**. This is deliberate: an unexpected `500` raised after the bank call (response mapping,
H2 write) must not be frozen as a final error, because the retry can reuse the same payment id and
still reach the bank's real answer. New terminal failure types only need to implement
`NonRetryableFailure`; transient ones need no marker at all.

A retry with a completed key returns that response with **`200 OK`**, not `201`: this request
created nothing, so it gets no `Location`. The service returns `PaymentOutcome(response, replayed)`;
the controller maps `replayed=false` to `201 + Location` and `replayed=true` to `200`. A retry while
the first attempt is `PROCESSING` or `RETRYABLE` throws `IdempotencyInProgressException` → `409
IDEMPOTENCY_KEY_IN_PROGRESS` immediately; the client polls again once the worker has resolved the
row.

The repository also stores a SHA-256 fingerprint of the six request fields, computed by
`RequestFingerprinter`. Reusing a key with a different body throws `IdempotencyConflictException` →
`409 IDEMPOTENCY_KEY_CONFLICT` in every state. The fingerprint is only a conflict check, not a
security control.

To retry without the original client, the reservation writes an encrypted `RequestSnapshot` into
the same row before the bank call: PAN and CVV as AES-GCM ciphertext, plus expiry, currency and
amount. `PaymentRetryWorker` drives `PaymentGatewayProcessor.retryPendingPayments()`, which
atomically claims each due `RETRYABLE` row (`PaymentsRepository.claimRetryable()`), rebuilds the
request from the snapshot and re-authorizes with the original payment id. The claim increments
`retry_count`; the following transient failure persists `next_retry_at` using
`RetryBackoff.delayFor(retryNumber)`: the first retry waits one base interval, the second doubles
it, capped at `payment.retry.max-interval-ms`, with equal jitter keeping each delay in
`[ceiling/2, ceiling]`. Only rows whose `next_retry_at` has elapsed are claimed, so the per-payment
schedule lives on the row rather than only in worker memory (`payment.retry.jitter-ratio=0` disables
jitter). After `payment.retry.max-attempts` background retries, the row becomes `FAILED` with
`RETRY_EXHAUSTED` and replays that code like any other terminal error. The worker is a plain
`@Scheduled(fixedDelayString = "${payment.retry.interval-ms:5000}")` trigger: each pass finishes
before the next countdown begins, so passes never overlap, and there is no global pass backoff that
could couple unrelated payments. The rebuilt request is **not**
validated again — it was already checked on the first attempt. The same conditional claim is the
only ownership move in the system; the client never touches a row's state on retry. Success →
`COMPLETED`, transient failure → `RETRYABLE` (next pass), 4XX or an exhausted budget → `FAILED`.
The PAN is encrypted once
at reservation and that ciphertext is the single copy written to `payments.encrypted_card_number`;
`PaymentRecord` holds only the bank outcome and masked last four, so there is no second GCM pass
and no duplicate PAN copy to keep in sync.

Both entry points converge on `PaymentGatewayProcessor.authorize`: bank call, record storage,
completion and failure routing are implemented once. `PaymentGatewayService` handles the mandatory
key, request validation, the reservation/replay decision, GET and all mapping from `PaymentRecord`
to public DTOs; it delegates every new attempt to `authorize`. Validation stays on the client path because a background retry reuses an already-validated
snapshot, so re-validating an expired card mid-flight would turn a retryable attempt into a terminal one.
A client request propagates the outcome to the caller; the worker catches a failed attempt after the
shared path has already moved the row to `RETRYABLE`/`FAILED` and continues with the next candidate.
With the key mandatory there
is no separate unkeyed baseline path to maintain.
Storing CVV at all (even encrypted) is a deliberate relaxation of the usual PCI DSS
"never retain sensitive authentication data" rule, made for autonomous retries in this in-memory
exercise; it appears in no log, metric, span or API response, and a production system would use a
short-lived, audited store instead.

## Consequences

- A client that generates one key per shopper attempt (for example a checkout/order id) can retry
  safely through transient bank failures: the background worker sends the same payment id to the
  bank again instead of creating a new authorization, and the client polls the key until it
  resolves.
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

- **Optional idempotency key**: matches the template and lets callers skip the header, but unkeyed
  requests cannot be replayed or recovered after a bank timeout, and the service needs a second
  unkeyed path alongside the state machine. Requiring the key removes that branch and makes every
  payment recoverable.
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
