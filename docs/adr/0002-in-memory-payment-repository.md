# 2. Embedded H2 repositories instead of process-local maps

- Status: Accepted
- Date: 2026-12-04
- Updated: 2026-12-11

## Context

The payment result must be retrievable by id after creation, and the idempotency state machine must
survive an individual request (ADR-0005). The first version used two `ConcurrentHashMap`s: one for
payment records and one for idempotency reservations. Once idempotency moved to H2, keeping payment
records in a separate in-memory map made the two halves of one retry inconsistent. Tests must still
run with `./gradlew test` and no Docker dependency.

## Decision

Use one embedded H2 table, `payments`, initialized from `src/main/resources/schema.sql`. The payment
id (generated before the bank call) is the primary key; the client's optional `idempotency_key` is
a unique, nullable column on the same row. A single `PaymentsRepository` owns all columns: `add` is
an id-based `MERGE` listing only payment columns, so writing a result cannot overwrite the idempotency
state on an in-flight or retryable attempt; `get` reconstructs the record, including `PaymentStatus`
from its wire name, and ignores reservation-only rows that have no status yet. `begin`/`complete`/
`markRetryable`/`fail` own the key, fingerprint, state and stored response columns of that same row.
A terminal failure is kept as `FAILED` with its error response, so a retry replays it; no row is ever
released or deleted.

The repository is a concrete class injected with Spring's `JdbcTemplate` and Jackson `ObjectMapper`:
there is one implementation and one consumer. Unit tests use `EmbeddedDatabaseBuilder` with the same
schema; Spring Boot integration tests use the datasource in `application.properties`.

## Consequences

- State is still lost on restart and cannot be shared between instances: H2 here is embedded and
  in-memory, not an external service. Production would point the same repository code at a shared
  database.
- No schema migrations tool, external database, or testcontainers: `schema.sql` uses
  `CREATE TABLE IF NOT EXISTS`, so the full test suite stays fast and deterministic.
- Payment details and idempotency state live in the same row, so there is no join or cross-store
  consistency problem, and a future multi-instance deployment needs one shared store.
- Swapping H2 for PostgreSQL later is a datasource/schema change; the service only sees `add`/`get`
  and idempotency state transitions.

## Alternatives considered

- **`ConcurrentHashMap` for payments**: the original choice, simple and thread-safe, but it left
  payment records and idempotency state in different stores with different durability semantics.
- **PostgreSQL via Testcontainers**: realistic but adds Docker and migration setup for a challenge
  that does not require an external database. Rejected as over-engineering.
- **Two tables, one per repository**: mechanically simpler SQL, but the payment id and its
  idempotency state can then diverge, and two repositories add indirection for no second consumer.
  One row in one repository keeps the atomic insert easy and the service wiring minimal.
- **JPA/Hibernate**: adds mapping and lifecycle machinery for one table and a handful of queries;
  `JdbcTemplate` keeps the SQL explicit and the dependency surface small.
