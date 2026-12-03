# Payment Gateway Challenge (Java)

An implementation of the Checkout.com engineering assessment: validate a merchant's card payment, ask the acquiring bank simulator to authorize it, store the terminal result in an internal payment record, and expose it for later retrieval. The core solution is deliberately small; the extra layers (idempotency, metrics, tracing, filters) are interview material and are called out explicitly below.

## 1. Challenge coverage

| Assessment requirement | Where it is implemented | Status |
| --- | --- | --- |
| JDK 17, Spring Boot skeleton, Gradle wrapper | `build.gradle`, `gradle/wrapper` | Done |
| `POST /payment` accepts card number, expiry month/year, currency, amount (minor units), CVV | `PaymentGatewayController`, `PostPaymentRequest` | Done |
| Validation: PAN 14-19 digits, month 1-12, future expiry, 3-letter ISO currency (max 3 codes), positive integer amount, CVV 3-4 digits | `validation/*Rule`, `PaymentRequestValidator`, `PaymentProperties` | Done; rejected requests get HTTP 400 `PAYMENT_REJECTED` and never reach the bank |
| Authorized / Declined from the bank's answer | `PaymentGatewayProcessor`, `PaymentStatus.fromAuthorized`, `BankPaymentResponse` | Done; odd-ending cards authorize, even-ending cards decline |
| Response contains id, status, last four digits, expiry, currency, amount; full PAN never returned | `PaymentResponseFactory`, `CardNumberMasker`, `PostPaymentResponse` | Done |
| `GET /payment/{id}` retrieves a previously made payment | `PaymentGatewayService`, `PaymentsRepository` | Done; 200 with the same response shape, 404 for unknown ids |
| In-memory test double repository is sufficient | `InMemoryPaymentsRepository` | Done; storage sits behind the `PaymentsRepository` port |
| Bank simulator at `POST http://localhost:8080/payments`, wire format `card_number` / `expiry_date` / `currency` / `amount` / `cvv` | `PaymentRequestMapper`, `BankPaymentRequest`, `HttpBankClient` | Done; `expiry_date` is formatted `MM/YYYY` |
| Simulator 400 / 503 behaviour | `HttpBankClient`, `CommonExceptionHandler` | Done; 400 → `BANK_REQUEST_INVALID` (400), 503 or connection failure → `BANK_UNAVAILABLE` (503) |
| Automated tests, code compiles, simple and maintainable | 74 tests in 10 suites, `./gradlew test` | Done; all green without Docker |
| OpenAPI / Swagger UI at `http://localhost:8090/swagger-ui/index.html` | `springdoc-openapi-starter-webmvc-ui`, `application.properties` | Done |
| Do not modify `imposters/` or `.editorconfig` | unchanged from the template | Done |

Four intentional additions go beyond the baseline: an optional `Idempotency-Key` protocol (including an in-progress `409`), request correlation/metrics, OpenTelemetry tracing, and OAuth2/JWT bearer-token authentication. All are documented below; none changes the core payment payload when the token is valid.

## 2. Running it

Prerequisites: JDK 17. Docker is only needed if you want the gateway to talk to the real bank simulator or to inspect traces locally.

```bash
./gradlew test            # 74 tests; uses mocks, no Docker required
docker compose up -d      # starts Mountebank (8080), Jaeger (16686), Keycloak (8081)
./gradlew bootRun         # starts the gateway on port 8090
```

On Windows use `gradlew.bat`. Swagger UI is at <http://localhost:8090/swagger-ui/index.html>. Jaeger UI is at <http://localhost:16686> — pick service `payment-gateway` to see the traces. If Jaeger is not running, the gateway still starts; span export failures are logged but do not affect payments.

Payment endpoints require a valid OAuth2 bearer token with a Keycloak client role. `docker compose up -d` also starts a local Keycloak on port 8081 and auto-imports the `payment-gateway` realm (public client `payment-api`, user `testuser` / `password`, client roles `payment_read` and `payment_write`) from [`keycloak/payment-gateway-realm.json`](keycloak/payment-gateway-realm.json). The gateway's `jwk-set-uri` already points at that realm. Fetch a token with the password grant:

```bash
TOKEN=$(curl -s -X POST http://localhost:8081/realms/payment-gateway/protocol/openid-connect/token \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  -d 'client_id=payment-api' \
  -d 'username=testuser' \
  -d 'password=password' \
  -d 'grant_type=password' | jq -r .access_token)
echo "$TOKEN"
```

If `jq` is not installed (common on Windows), run the same `curl` without the pipe and copy the `access_token` value from the JSON output.

Two demo users are imported: `testuser` / `password` has both roles and can create and read payments; `readonlyuser` / `password` has only `payment_read`, so its POST requests get `403 FORBIDDEN` — useful for checking the authorization path.

In Postman, add an **Authorization → Bearer Token** header with this value, or configure OAuth 2.0 with Grant Type `Password Credentials`, Auth URL `http://localhost:8081/realms/payment-gateway/protocol/openid-connect/auth`, Token URL `http://localhost:8081/realms/payment-gateway/protocol/openid-connect/token`, Client ID `payment-api`, Username `testuser`, Password `password`. Health, metrics and Swagger stay public.

A quick end-to-end check against the simulator:

```bash
curl -i -X POST http://localhost:8090/payment \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Idempotency-Key: order-123' \
  -d '{"card_number":"2222405343248877","expiry_month":4,"expiry_year":2030,"currency":"GBP","amount":1050,"cvv":"123"}'
```

Use the same `Authorization` header on `GET /payment/{id}`. Use a card ending in `1/3/5/7/9` for `Authorized`, `2/4/6/8` for `Declined`, and `0` for the simulator's `503`.

## 3. API contract

### Authentication

Every `/payment*` request must carry an OAuth2 bearer token. Spring Security's resource-server chain verifies the JWT signature and expiry against the configured JWK set before the controller runs. Authorization is by Keycloak client role: Spring's built-in `JwtAuthenticationConverter` is given a small lambda that reads `resource_access.payment-api.roles` into `ROLE_*` authorities. `POST /payment` requires `payment_write`; `GET /payment/**` requires `payment_read`. Roles are checked in the security chain only, never passed downstream as business identity. Missing or invalid tokens get `401 UNAUTHENTICATED`; a valid token without the required role gets `403 FORBIDDEN`. Both use the same `{errorCode, message}` contract through a custom `AuthenticationEntryPoint` and `AccessDeniedHandler`.

Any caller with `payment_read` can read any payment id; the id is the only lookup key, and idempotency keys are global. To grant roles to a different user, add `clientRoles` under that user in the realm JSON and re-import the realm (remove the Keycloak container, then `docker compose up -d keycloak`).

### `POST /payment`

Request:

```json
{
  "card_number": "2222405343248877",
  "expiry_month": 4,
  "expiry_year": 2030,
  "currency": "GBP",
  "amount": 1050,
  "cvv": "123"
}
```

`200 OK` response:

```json
{
  "id": "8a2e5f14-8b1e-4a0c-a3d5-0f7c1c9b6f11",
  "status": "Authorized",
  "cardNumberLastFour": 8877,
  "expiryMonth": 4,
  "expiryYear": 2030,
  "currency": "GBP",
  "amount": 1050
}
```

`status` is `Authorized` or `Declined` for terminal results. An invalid merchant request is `Rejected` at the gateway boundary: no id is stored, the bank is never called, and the client gets `400` with `PAYMENT_REJECTED`. The bank's `authorization_code` is stored in the internal `PaymentRecord` but is deliberately absent from this response.

#### Idempotency (optional header)

`Idempotency-Key` accepts 1-255 characters from `[A-Za-z0-9._~-]`. It is an optional extension; requests without it behave exactly like the baseline API.

- The payment id is allocated **before** the bank call and the key is reserved with `putIfAbsent`. Only one concurrent caller wins; the bank is called once.
- Same key + same body: replay of the stored terminal response with the **same id**; no second authorization.
- Same key + different body: `409 IDEMPOTENCY_KEY_CONFLICT`.
- Same key while the winner is still talking to the bank: `409 IDEMPOTENCY_KEY_IN_PROGRESS`. No id is returned; clients retry the same POST after the result is stored.
- Only terminal results are cached. Validation failures and bank `503`s release the key, so a retry can succeed.

### `GET /payment/{id}`

- `200`: the same payment response as above.
- `409`: the id has been reserved but the bank result is not ready yet; body is `IDEMPOTENCY_KEY_IN_PROGRESS`.
- `404`: unknown id; `400`: path segment is not a UUID.

### Errors

Every error has one shape: `{"errorCode": "...", "message": "..."}`. The code is a stable machine-readable identifier; the HTTP status is mapped explicitly in `CommonExceptionHandler`, not stored in the enum. Validation failures return the first concrete field message; bank and internal failures return generic messages, with details only in server logs.

| `errorCode` | HTTP | Meaning |
| --- | --- | --- |
| `PAYMENT_REJECTED` | 400 | Merchant request failed validation; bank was not called |
| `INVALID_PAYMENT_ID` | 400 | Path id is not a UUID |
| `MALFORMED_REQUEST` | 400 | Body is not valid JSON or field types are wrong |
| `INVALID_IDEMPOTENCY_KEY` | 400 | `Idempotency-Key` header is malformed |
| `IDEMPOTENCY_KEY_CONFLICT` | 409 | Key reused with a different request body |
| `IDEMPOTENCY_KEY_IN_PROGRESS` | 409 | Winner still processing this key; retry the same POST |
| `UNAUTHENTICATED` | 401 | Missing or invalid bearer token |
| `FORBIDDEN` | 403 | Authenticated caller lacks a required authority (reserved for future scope checks) |
| `PAYMENT_NOT_FOUND` | 404 | No payment exists for the id |
| `BANK_REQUEST_INVALID` | 400 | Bank answered 400: the gateway-side request was invalid |
| `BANK_UNAVAILABLE` | 503 | Bank answered 5xx, timed out, or is unreachable; safe to retry |
| `UNEXPECTED_ERROR` | 500 | Last-resort handler; never exposes a stack trace |

Every response includes `X-Request-ID`; `/payment*` responses also set `Cache-Control: no-store` and `X-Content-Type-Options: nosniff`.

## 4. Architecture

```text
HTTP request
  -> filter package: CorrelationIdFilter / SecurityHeadersFilter
  -> Spring Security resource server: BearerTokenAuthenticationFilter
       -> JwtDecoder                           (signature + exp via JWK set)
  -> PaymentGatewayController                  (HTTP mapping only)
  -> PaymentGatewayService                     (use-case orchestration)
       -> IdempotencyHandler                   (key, reserve first, replay/release)
       -> PaymentRequestValidator              (composite of small rules)
       -> PaymentGatewayProcessor              (all bank interaction)
            -> PaymentRequestMapper            (DTO -> bank wire format)
            -> BankClient / HttpBankClient     (port / HTTP adapter)
            -> AuthorizationResult             (status + authorization_code)
       -> PaymentRecord                        (internal model with authorization code)
  -> PaymentsRepository / InMemory...          (id lookup, stores PaymentRecord)
  -> PaymentResponseFactory                    (PaymentRecord -> public response, no auth code)
  -> CommonExceptionHandler + ErrorCode        (one error contract)

Cross-cutting: PaymentMetricsAspect (AOP)
  -> processor package: call Timer, error Counter, outcome Counter, span tags
  -> service package: duration Timer tagged by method, rejected / notFound Counters, span tags
  -> PaymentMetrics / MicrometerPaymentMetrics (port / adapter)
  -> Tracer (Micrometer Tracing / OpenTelemetry bridge) adds payment.id / status / error tags
```

The service knows nothing about the bank's wire format, metrics, tracing or Spring Security. Authentication happens in the security chain before the controller; the service never sees the token or any claim. Mapping, HTTP and status translation live behind the processor; the processor returns an internal `AuthorizationResult`, the service builds an immutable `PaymentRecord` (with the authorization code) for the repository, and `PaymentResponseFactory` maps that record back to the public DTO. Metrics and span tags are woven in by package-level pointcuts; validation rules, storage, bank, clock and id generation are replaceable ports. Static helpers (`CardNumberMasker`, `CurrencyNormalizer`, `RequestFingerprint`) stay pure functions instead of becoming dependency-injected beans.

Design principles used in the interview walkthrough:

- **SRP**: one reason to change per class — orchestration, idempotency, validation, bank interaction, storage, error mapping and observability are separate.
- **OCP**: add a validation rule by implementing `PaymentValidationRule` and registering a bean; new statuses are tags, not new counter fields; new service/processor classes in those packages are instrumented automatically.
- **DIP / ports and adapters**: high-level code depends on interfaces (`BankClient`, `PaymentsRepository`, `PaymentMetrics`, `IdGenerator`, `Clock`), all constructor-injected.
- **KISS / YAGNI**: no resolver bean for a one-line status mapping, no unused derived APIs, no abstraction added for a hypothetical second acquirer or Luhn check. Template names such as `GetPaymentResponse`, `PostPaymentRequest` and `PaymentStatus.getName()` were preserved.
- **Explicit over implicit**: typed `BankProperties` / `PaymentProperties` instead of string `@Value`s; currency normalization in one place; HTTP status chosen in the handler, not hidden in `ErrorCode`.

## 5. Security and data handling

- Every `/payment*` call is authenticated with an OAuth2 JWT validated locally against the configured JWK set, so there is no per-request introspection call. No custom claim is required and the token is never logged.
- The gateway does not store caller identity on the `PaymentRecord`; the payment id is the only lookup key and idempotency keys are global.
- The full PAN and CVV are never stored or returned; responses and stored records contain only `cardNumberLastFour`.
- The bank's `authorization_code` is kept in the internal `PaymentRecord` for reconciliation, but neither endpoint returns it.
- Idempotency reservations hold a SHA-256 digest of the request fields, never the raw card data. A production system should use keyed HMAC and a TTL.
- Logs mask the PAN as `****8877`, the HTTP adapter does not log bodies, and unexpected exceptions are not serialized to clients.
- `X-Request-ID` is sanitized and truncated before it reaches logs, preventing header injection into log lines.
- Span tags are limited to low-cardinality, non-sensitive values (`payment.id`, `payment.status`, `processor.error`); PAN, CVV and `authorization_code` never enter logs, metrics or traces.
- Payment responses are marked `no-store` and `nosniff`.
- Supported currencies and bank timeouts are validated/typed configuration; an invalid currency set fails at startup.

## 6. Observability

Observability is split into three complementary signals, as it should be: **logs**, **metrics** and **traces**.

**Logs and correlation**

- `X-Request-ID` is generated or propagated by `CorrelationIdFilter`, written to MDC, and included in every log line via `logging.pattern.level`. The pattern also emits `traceId` and `spanId`: `%5p [requestId=%X{requestId:-none},traceId=%X{traceId:-},spanId=%X{spanId:-}]`.
- Grep by `requestId` to follow one request inside the gateway; grep by `traceId` to follow it across services.

**Tracing**

- Dependencies: `io.micrometer:micrometer-tracing-bridge-otel` and `io.opentelemetry:opentelemetry-exporter-otlp`. Spring Boot 3 auto-instruments MVC requests and `RestTemplate`, creating a server span and a client span for the bank call, and propagates W3C `traceparent`/`tracestate`.
- `management.tracing.propagation.type=w3c`, sampling is `1.0` for local development, and `management.otlp.tracing.endpoint=http://localhost:4318/v1/traces` points at Jaeger (or any OTLP collector). Lower sampling, ideally tail-based, in production.
- `PaymentMetricsAspect` injects Micrometer's `Tracer` and adds non-sensitive tags to the active span: `payment.id`, `payment.status`, `processor.error`, `payment.error`. Business classes still contain zero tracing code.
- Jaeger UI: <http://localhost:16686>, service `payment-gateway`. The Mountebank simulator ignores `traceparent` but the client span still records the bank call's duration and status.

**Metrics**

- `payment.gateway.processor.call` — timer around the processor package (request mapping, bank call, status translation); recorded in `finally`.
- `payment.gateway.processor.error` — counter for processor calls that raised `BankException`.
- `payment.gateway.service.duration{method}` — end-to-end use-case timer, tagged with the service method name.
- `payment.gateway.outcome{status}` — terminal result counts (`Authorized`, `Declined`).
- `payment.gateway.rejected`, `payment.gateway.notfound` — validation and lookup failures.
- Actuator exposes `health`, `info` and `metrics`. Example:

```bash
curl http://localhost:8090/actuator/metrics/payment.gateway.processor.call
```

MDC uses `ThreadLocal`; asynchronous dispatch would require explicit context propagation (for example a `TaskDecorator`). Tests disable sampling via `src/test/resources/application.properties`, so no spans are exported during CI.

## 7. Tests

`./gradlew test` runs **74 tests in 10 suites**, all passing, with no Docker dependency:

- `PaymentGatewayControllerTest`: HTTP contract, wire format, error codes, bank 400/503 split, masked responses, authorization code stored internally but never exposed, idempotent replay/conflict/in-progress 409, and safe retry after failure.
- `HttpBankClientTest` (`MockRestServiceServer`): exact bank request JSON and HTTP-to-exception mapping.
- `PaymentGatewayProcessorTest`: request translation, authorization/decline mapping, authorization code propagation, failure propagation.
- Rule and validator tests: all field boundaries, including fixed-clock expiry tests.
- `IdempotencyHandlerTest`: id allocation before action, key normalization, replay, conflict, 8-thread concurrency (one bank call, one id), and key release after failure.
- `PaymentGatewayServiceTest`: orchestration with mocked collaborators, record-to-response mapping on both endpoints, and no duplicate authorization on replay.
- `PaymentMetricsAspectTest`: processor success/failure/non-payment cases, service timing on success and exception paths, rejected/not-found counters, and span tags (`payment.id`, `payment.status`, `processor.error`, `payment.error`) — without an AOP proxy.
- `SecurityIntegrationTest`: missing/invalid tokens return 401 before the bank call, `payment_write` is required to create a payment, `payment_read` to read one, and a token without the required role gets 403 without calling the bank.

## 8. Assumptions and known trade-offs

- The idempotency protocol and the reasoning behind reserve-first / in-progress `409` are recorded in [ADR 0001](docs/adr/0001-idempotency.md).
- JWT validation needs `spring.security.oauth2.resourceserver.jwt.jwk-set-uri`; the demo value points at the local Keycloak realm started by `docker compose`. Tests run with `payment.security.enabled=false` except `SecurityIntegrationTest`, which turns security on and mocks `JwtDecoder`. To skip authentication entirely while developing, run `./gradlew bootRun --args='--payment.security.enabled=false'`.
- Authentication is only a gate: the gateway does not model tenants or per-caller ownership. Add tenant scoping in the service and repository if the product later needs it.
- Supported currencies default to `EUR`, `GBP`, `USD` via `payment.supported-currencies` in `application.properties`; the assessment allows at most three, and startup validation enforces that.
- A card is valid through the end of its expiry month; `04/2030` is accepted until `2030-04-30`. Amounts are minor units (`1050` = £10.50). The bank's `authorization_code` is stored in the internal `PaymentRecord` for reconciliation and support, but is not exposed because the required response contract does not include it.
- Storage is an in-memory `ConcurrentHashMap`, which the assessment explicitly permits. It is not durable and is per-process. Idempotency reservations are another in-memory map and currently have no TTL; a production implementation should use a database with a unique key index, a status column/row lock and expiry.
- Tracing sampling is `1.0` locally so every request is visible in Jaeger. In production it should be much lower (or tail-based at the collector) to control storage cost; error spans can still be kept. A long-term setup would send OTLP to a central collector and backend (Tempo/Jaeger/Zipkin) rather than to a local container.
- `PaymentStatus.PROCESSING` is no longer returned: an in-flight payment produces `409 IDEMPOTENCY_KEY_IN_PROGRESS` instead. The challenge's terminal statuses remain `Authorized` and `Declined`.
- `cardNumberLastFour` is an `int` inherited from the template, so a last-four value such as `0000` loses its leading zeros. This does not affect the sample cards used by the simulator.
- The template's `GetPaymentResponse` is kept for compatibility but unused: `GET /payment/{id}` returns `PostPaymentResponse`, which has the same fields and keeps one response contract for both endpoints.
