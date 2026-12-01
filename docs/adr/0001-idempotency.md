# ADR 0001: Idempotency by reserve-first, replay-from-repository

- **Status**: Accepted
- **Date**: 2026-11-30
- **Scope**: `POST /payment` with the optional `Idempotency-Key` header

## Context

A payment API must tolerate client retries: a lost response, a double-click or a gateway restart must not authorize the same card twice. The challenge does not require idempotency, but it is the first thing a reviewer asks about in a payment flow. The solution must work with the challenge's constraints: an in-memory repository, a single process, and a bank simulator that has no idempotency support of its own.

The key questions were: (1) who owns the key, (2) what is stored under it, and (3) what a concurrent caller with the same key should receive while the bank call is still in flight.

## Options considered

1. **No idempotency (baseline behaviour).** Simplest, but a retried POST charges the card twice. Rejected.
2. **Store the full public response in the idempotency entry with a `CompletableFuture`; make concurrent callers block until it completes.** Gives a single response for all callers, but blocks request threads on a slow bank, creates two copies of the result (idempotency store and repository) that can drift, and has no answer for a caller that arrives after a restart. Rejected.
3. **Two-step update: reserve an empty entry, then write the result to it.** The reserve and the write are separate operations, so two threads can both observe "not ready" and both call the bank. Rejected as unsafe.
4. **Reserve an immutable slot with `putIfAbsent` before doing any work; keep the internal `PaymentRecord` only in the payment repository.** One caller wins the key and calls the bank; losers either replay the stored record (mapped to a public response by the service) or get `409 IDEMPOTENCY_KEY_IN_PROGRESS`. Chosen.

## Decision

`IdempotencyHandler` owns the entire protocol; the service only supplies an action to run.

1. The payment `UUID` is generated **before** the reservation. The same id is used by the winner's record and by losers, so it is safe to hand out early.
2. `reservations.putIfAbsent(key, new IdempotencySlot(id, fingerprint))` elects exactly one winner. Keys are global because the gateway does not model tenants. The slot is immutable and holds only the id and a SHA-256 digest of the canonical request fields; it never holds a `PaymentRecord`, a `PostPaymentResponse` or raw card data.
3. The winner runs validation, bank authorization and record construction, then stores the terminal `PaymentRecord` (including the bank's `authorization_code`) in `PaymentsRepository`. The service maps that record to the public response afterwards. Any `RuntimeException` (validation, bank 400/503, unexpected error) removes the reservation with `remove(key, slot)`, so the key can be retried and no error response is cached.
4. A loser with the same fingerprint checks the repository: a stored record is mapped to the same public response and replayed; a missing record means the winner is still working, so the call returns `409 IDEMPOTENCY_KEY_IN_PROGRESS` through the single `{"errorCode", "message"}` contract.
5. A loser with a different fingerprint gets `409 IDEMPOTENCY_KEY_CONFLICT`.
6. `GET /payment/{id}` consults `isPending(id)` when the repository has no record, and returns the same `409` instead of a misleading `404`.

The header is optional and strongly validated (`[A-Za-z0-9._~-]{1,255}`); requests without it follow the baseline path with no reservation.

## Consequences

**Positive**

- A key produces at most one bank call, even under concurrent requests (covered by an 8-thread test).
- There is one source of truth for the result: the payment repository. No dual-write or stale copy in the idempotency store.
- Losers get an explicit, retryable signal instead of a misleading `404` or a second bank call; no request thread is blocked.
- Failures release the key, so a transient bank `503` does not permanently poison a client's key.

**Costs and limitations**

- The reservation map is in-memory and has no TTL. It is per-process, so it cannot provide idempotency across scaled instances, and a crashed winner can leave an orphaned slot until restart. The challenge permits in-memory storage; production needs a database row with a unique key index, a `PENDING` status and expiry.
- `isPending` scans reservation values; acceptable at this scale, but a production store would query by id.
- The fingerprint is a plain SHA-256 digest, not a keyed HMAC. The request format is fixed and internal here; a real system should use a keyed HMAC with a rotating secret and define which fields participate.
- Because failed calls are not cached, a retry after the bank actually authorized but the response was lost can still double-charge. Closing that gap requires a persisted `PENDING` record with a durable state machine and reconciliation against the processor.

**Production migration path**

Replace `ConcurrentHashMap` with a table keyed by `idempotency_key` (add a tenant column if the product later needs multi-tenancy), insert the `PENDING` row with the allocated id and fingerprint in one atomic statement, lock that row while calling the bank, and write the terminal result in the same transaction. Keep the same external contract (`200` replay, `409` in progress, `409` conflict) so clients do not need to change.
