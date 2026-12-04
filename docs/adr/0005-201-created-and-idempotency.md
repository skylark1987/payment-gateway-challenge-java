# 5. 201 Created with Location, no idempotency key

- Status: Accepted
- Date: 2026-12-04

## Context

`POST /payment` creates a new payment resource: it generates a UUID, stores a `PaymentRecord` and
returns that id. The challenge does not prescribe an HTTP status code, and the original
implementation returned `200 OK`. An idempotency key would make retries safe, but the challenge
does not ask for one and adding it would expand the API contract.

## Decision

Return `201 Created` with a `Location: /payment/{id}` header on success. The response body is
unchanged. Do not introduce an idempotency key in this assessment.

## Consequences

- The status code matches the resource-creation semantics and lets clients discover the new
  resource without parsing the body.
- Controller tests, security integration tests, the OpenAPI annotations and the generated
  `docs/openapi.yaml` were updated together, so all views of the contract agree.
- Without an idempotency key, a retry after a bank timeout can create a second payment id for the
  same shopper attempt. The bank simulator has no real money movement, so this is acceptable here;
  in production an `Idempotency-Key` header with a persisted key would be required.
- `503 BANK_UNAVAILABLE` still suggests retrying, but callers should be aware of the duplicate
  risk described above.

## Alternatives considered

- **Keep `200 OK`**: simpler and matches the template, but less precise about resource creation.
- **`202 Accepted`**: incorrect here because authorization is synchronous and the terminal result
  is already in the response.
- **`201` plus idempotency key**: the right production design, but out of scope for this challenge.
