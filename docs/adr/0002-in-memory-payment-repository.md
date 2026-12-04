# 2. In-memory repository instead of a database

- Status: Accepted
- Date: 2026-12-04

## Context

The payment result must be retrievable by id after creation. The challenge states that a real
storage engine is not required and that the provided test double is acceptable. Tests must run
with `./gradlew test` with no Docker dependency.

## Decision

Use `PaymentsRepository` backed by a `ConcurrentHashMap<String, PaymentRecord>` and inject an
immutable `PaymentRecord` built by the service. The repository is a concrete class rather than an
interface because there is only one implementation and no second consumer.

## Consequences

- State is lost on restart and cannot be shared between instances.
- No schema migrations, no connection pool, no testcontainers; the full test suite stays fast and
  deterministic.
- Swapping in a real store later means changing `PaymentsRepository` and its callers; the rest of
  the service is unaffected.

## Alternatives considered

- **H2 or PostgreSQL via Testcontainers**: realistic but adds Docker and migration setup for a
  capability the challenge explicitly does not ask for. Rejected as over-engineering.
