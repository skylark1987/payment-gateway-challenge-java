# ADR-0007: Contract-first OpenAPI with generated DTOs

## Status

Accepted.

## Context

The merchant-facing wire format (field names, validation constraints, error codes, security
scheme) was previously described by Spring annotations on the controller and DTOs, and an
`openapi.yaml` snapshot was generated *from* that code via `./gradlew generateOpenApiDocs`. That
makes the code the source of truth and the contract a derived artifact: the spec can drift from
what the code actually does, and there is no guard that a contract change is intentional.

A parallel implementation in the assessment repo already used the opposite direction: a
hand-maintained spec generates the Java models at build time. Adopting that keeps the contract as
the single source of truth.

## Decision

`src/main/resources/openapi/payment-gateway.yaml` is the source of truth for the wire contract.
The `org.openapi.generator` Gradle plugin generates the public DTOs (`PostPaymentRequest`,
`PostPaymentResponse`, `GetPaymentResponse`, `ErrorResponse`) into `build/generated/openapi` at
build time; `compileJava` depends on `openApiGenerate`, so generated classes are never hand-edited.

Key choices:

- **Models only.** `apis=false` and `supportingFiles=false`: the controller and service remain
  hand-written so the `ErrorCode` contract, idempotency state machine, CVV encryption snapshot and
  background worker are untouched. This project is not a ring1012-style outbox implementation.
- **Reuse the domain enums.** `typeMappings`/`importMappings` map `PaymentStatus` and `ErrorCode`
  to `com.checkout.payment.gateway.enums.*`, preserving `@JsonValue` wire values, the default
  messages and the state-machine types. The generator's duplicate enum files are removed after
  generation.
- **Bean validation, stable messages.** The generated request carries `@NotNull`, `@Pattern`,
  `@Min`, `@Max` from the spec. `PaymentRequestValidator` runs those constraints first (mapping
  violations to the existing published messages) and then the business rules a schema cannot
  express (expiry in the future, currency is in the configured acquirer set of at most three payable ISO 4217 codes). Running schema
  validation first also guards the business rules against the generated `Integer` wrapper types.
  Field shape is not duplicated in Java rules: `CardNumberRule`, `CvvRule`, `AmountRule` and the
  month/year/currency-format checks were removed. `currency` uses a pattern that tolerates
  surrounding whitespace, and `expiry_year` has `minimum: 1`, so the old "year is required"
  message is still produced by the validator's mapping.
- **Sensitive fields.** `format: password` on `card_number` and `cvv` makes the generator's
  `toString()` emit `*`, preserving the no-PAN/CVV-in-logs rule without a custom template.
- **Live docs.** Swagger UI is served the same spec file via `springdoc.swagger-ui.url`;
  `springdoc.api-docs.enabled=false` disables the code-derived spec, so docs cannot drift from the
  compiled models.
- **Bank contract is separate.** The acquiring bank is an external service, so its wire format
  lives in `src/main/resources/openapi/bank-simulator.yaml` and a second `openApiGenerateBank`
  task generates `BankPaymentRequest`/`BankPaymentResponse` into the dedicated
  `com.checkout.payment.gateway.bank.model` package. Keeping a separate spec and package makes it
  explicit which format belongs to the bank versus our public API. Bean validation is off for the
  bank models (we validate at our own edge); `format: password` still masks PAN/CVV in `toString()`.

## Alternatives considered

- **Keep code-first** and regenerate the snapshot in CI, failing on a diff. Less build machinery,
  but the contract stays a derived artifact and there is no pre-compile guarantee that the models
  match the published spec.
- **Generate API interfaces too** (`apis=true`), with the controller implementing them. More
  thorough, but conflicts with the hand-written `@PreAuthorize`/`@RequestHeader(required=false)`
  setup and the deliberate error-contract behaviour; more churn for no gain here.
- **Custom mustache templates** to mask sensitive fields in `toString()`. Rejected in favour of
  the built-in `format: password` handling, which needs no template maintenance.

## Consequences

- Changing the API means editing the spec; models follow automatically on the next build.
- The generated classes live under `build/` and are not committed; only the spec is.
- The controller carries no Swagger annotations (`@Operation`, `@ApiResponse`, `@Tag`, etc.): with
  `api-docs.enabled=false` they produced no output and could drift from the spec. Only annotations
  that drive runtime behaviour stay — `@RestController`, `@PostMapping`/`@GetMapping`, `@RequestBody`,
  `@PathVariable`, `@RequestHeader(required=false)` and `@PreAuthorize`.
- `OpenApiSpecificationTest` guards the public contract and `BankContractTest` guards the bank
  contract (including `toString()` masking), so an accidental spec edit fails CI.
