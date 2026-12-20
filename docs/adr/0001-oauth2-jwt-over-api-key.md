# 1. OAuth2 JWT resource server instead of API key

- Status: Accepted
- Date: 2026-12-04

## Context

The payment API must authenticate merchants and distinguish read access from write access. The
challenge explicitly allows extra layers as interview material, and Keycloak is already available
in the local compose stack. A shared static secret would be simpler to implement but carries no
expiry, no standard role model and no delegation story.

## Decision

Run `payment-gateway` as an OAuth2 resource server. Spring Security validates Keycloak-issued
JWTs locally against the configured JWK set; client roles under
`resource_access.payment-api.roles` are mapped to `ROLE_*` authorities. `POST /payment` requires
`payment_write`, `GET /payment/{id}` requires `payment_read`, enforced by `@PreAuthorize`.

## Consequences

- Tokens are short-lived and revocable at the issuer; no server-side session is kept.
- The gateway never sees or forwards user identity into the business layer; payment id is the only
  lookup key.
- Local demo needs Keycloak running, or `--payment.security.enabled=false`.
- The security scheme is declared explicitly in the hand-maintained OpenAPI contract
  (`src/main/resources/openapi/payment-gateway.yaml`), since it cannot be inferred from
  `@PreAuthorize`.

## Alternatives considered

- **API key**: opaque static secret; manual rotation, no expiry, no standard scope/role support.
  Rejected.
- **HTTP Basic / mTLS**: either too weak for third-party merchants or too heavy for this challenge.
