# Architecture decision records

Short records of decisions that are not obvious from the code itself. See the README for the
architecture overview, API contract and running instructions.

- [0001 - OAuth2 JWT resource server instead of API key](0001-oauth2-jwt-over-api-key.md)
- [0002 - In-memory repository instead of a database](0002-in-memory-payment-repository.md)
- [0003 - Observability through AOP and Micrometer](0003-aop-observability.md)
- [0004 - Ordered validation rules, first error wins, no Luhn check](0004-validation-rules.md)
- [0005 - 201 Created with Location and an optional Idempotency-Key](0005-201-created-and-idempotency.md)
- [0006 - Encrypt stored PAN with AES-GCM; never store CVV](0006-card-data-encryption.md)
