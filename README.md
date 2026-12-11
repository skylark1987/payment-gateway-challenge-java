# Payment Gateway Challenge (Java)

An implementation of the Checkout.com engineering assessment: validate a merchant's card payment, ask the acquiring bank simulator to authorize it, store the terminal result in an internal payment record, and expose it for later retrieval. The core solution is deliberately small; the extra layers (metrics, tracing, authentication) are interview material and are called out explicitly below.

Business metrics, OpenTelemetry tracing, OAuth2/JWT bearer-token authentication with client-role authorization and optional `Idempotency-Key` retries go beyond the baseline. They are documented below; none changes the core payment payload when the token is valid.

## 1. Architecture at a glance

Component boundaries and the cross-cutting concerns that wrap them:

```mermaid
flowchart TD
    Client --> Security["Spring Security<br/>JWT verify + role check"]
    Security --> Controller["PaymentGatewayController<br/>HTTP mapping only"]
    Controller --> Service["PaymentGatewayService<br/>use-case orchestration"]
    Service --> Validator["PaymentRequestValidator<br/>ordered small rules"]
    Service --> Processor["PaymentGatewayProcessor<br/>bank interaction"]
    Processor --> HttpClient["HttpBankClient<br/>timeouts, 400/503 mapping"]
    HttpClient -->|"POST /payments + Idempotency-Key = payment id"| Bank["Bank simulator :8080"]
    Service --> Repository["PaymentsRepository<br/>payment + idempotency columns<br/>PROCESSING → COMPLETED / RETRYABLE / FAILED"]
    Repository --> Payments[("payments table<br/>embedded H2")]
    Service --> Factory["PaymentResponseFactory<br/>masked public DTO"]
    Aspect["PaymentMetricsAspect<br/>outcome/error counters + span tags"] -.-> Service
    Auto["Spring Boot auto<br/>http.server/client.requests, JVM, traces"] -.-> Security
```

A `POST /payment` request in detail, including the three terminal paths and where the custom counters fire:

```mermaid
sequenceDiagram
    participant Client
    participant Security
    participant Controller
    participant Service
    participant Validator
    participant Processor
    participant Bank as Bank simulator
    participant Repository

    Client->>Security: POST /payment + Bearer JWT + Idempotency-Key (optional)
    Security->>Security: verify JWT via JWK set, check payment_write
    Security->>Controller: authenticated request
    Controller->>Service: processPayment(request, idempotencyKey)
    alt key completed
        Service-->>Controller: cached first response + replayed=true (same id, no bank call)
        Controller-->>Client: 200 OK with the original response (no new resource)
    else key still processing
        Service-->>Client: 409 IDEMPOTENCY_KEY_IN_PROGRESS (retry shortly)
    else new key or no key
        Service->>Validator: validate(request)
        alt validation fails
            Validator-->>Service: first rule error
            Note over Service: count error by exception class
            Service-->>Client: 400 PAYMENT_REJECTED (bank not called)
        else validation passes
            Validator-->>Service: ok
            Service->>Processor: authorizePayment(request, paymentId)
            Processor->>Bank: POST /payments + Idempotency-Key = paymentId
            alt bank answers 200
                Bank-->>Processor: authorized true or false
                Processor-->>Service: AuthorizationResult with status and auth code
                Service->>Repository: save PaymentRecord
                Note over Service: complete the reserved key with the response
                Service-->>Controller: PostPaymentResponse (create) / GetPaymentResponse (read)
                Controller-->>Client: 201 Created with Location, id, status and masked last four
            else bank answers 503 (retryable)
                Bank-->>Processor: error response
                Processor-->>Service: BankUnavailableException
                Note over Service: H2 row becomes RETRYABLE, payment id is kept
                Service-->>Client: 503 BANK_UNAVAILABLE
                Client->>Service: retry with same Idempotency-Key + body
                Note over Service: RETRYABLE → PROCESSING, same payment id sent to bank
            else bank answers 400 (terminal)
                Bank-->>Processor: error response
                Processor-->>Service: BankRequestInvalidException
                Note over Service: H2 row becomes FAILED with the error response stored
                Service-->>Client: 400 BANK_REQUEST_INVALID
                Client->>Service: retry with same Idempotency-Key + body
                Note over Service: FAILED replays the stored error; bank is not called
                Service-->>Client: same 400 error
            end
        end
    end
```

`GET /payment/{id}` follows the same security chain and then a short path: controller → service → repository → response factory → 200, or `404 PAYMENT_NOT_FOUND` when the id is unknown.

## 2. Running it

Prerequisites: JDK 17. Docker is only needed if you want the gateway to talk to the real bank simulator or to inspect traces locally. For a token-free local demo, run `./gradlew bootRun --args='--payment.security.enabled=false'`; tests use the same switch except `SecurityIntegrationTest`, which turns security on and mocks `JwtDecoder`.

```bash
./gradlew test            # 78 tests; uses mocks, no Docker required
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

Repeat that exact call with the same `Idempotency-Key`: you get the same payment id in the body with `200 OK` (the first call was `201 Created`) and the bank is called only once. Use the same `Authorization` header on `GET /payment/{id}`. Use a card ending in `1/3/5/7/9` for `Authorized`, `2/4/6/8` for `Declined`, and `0` for the simulator's `503`.

### Container image

`Dockerfile` is a two-stage build: Gradle produces the boot jar in a JDK image, and the runtime image contains only the JRE and that jar.

```bash
docker build -t payment-gateway .
docker run --rm -p 8090:8090 \
  --add-host=host.docker.internal:host-gateway \
  -e BANK_SIMULATOR_BASE_URL=http://host.docker.internal:8080 \
  -e SPRING_SECURITY_OAUTH2_RESOURCE_SERVER_JWT_JWK_SET_URI=http://host.docker.internal:8081/realms/payment-gateway/protocol/openid-connect/certs \
  -e MANAGEMENT_OTLP_TRACING_ENDPOINT=http://host.docker.internal:4318/v1/traces \
  payment-gateway
```

`--add-host` is only needed on Linux; Docker Desktop resolves `host.docker.internal` already. The defaults in `application.properties` point at `localhost`, which inside the container is the container itself, so each dependency URL must be overridden. Add `-e PAYMENT_SECURITY_ENABLED=false` for a token-free local demo. In a real deployment these services live on a shared network and the URLs point at their service names instead.

## 3. API contract

### Authentication

Every `/payment*` request must carry an OAuth2 bearer token. Spring Security's resource-server chain verifies the JWT signature and expiry against the configured JWK set before the controller runs. The filter chain only requires authentication; the required Keycloak client role is declared on each controller method with `@PreAuthorize`: `POST /payment` requires `payment_write`, `GET /payment/**` requires `payment_read`. Spring's built-in `JwtAuthenticationConverter` is given a small lambda that reads `resource_access.payment-api.roles` into `ROLE_*` authorities. Roles are never passed downstream as business identity. Missing or invalid tokens get `401 UNAUTHENTICATED`; a valid token without the required role gets `403 FORBIDDEN`. Both use the same `{errorCode, message}` contract through a custom `AuthenticationEntryPoint`, the resource-server `AccessDeniedHandler`, and a method-security `AccessDeniedException` handler.

Any caller with `payment_read` can read any payment id; the id is the only lookup key. To grant roles to a different user, add `clientRoles` under that user in the realm JSON and re-import the realm (remove the Keycloak container, then `docker compose up -d keycloak`).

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

`201 Created` response (with a `Location: /payment/{id}` header):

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

The `Location` header points at the created resource (only on `201`). An optional `Idempotency-Key` header makes retries safe: generate one key per shopper attempt (for example an order id), and a repeated request returns the first response verbatim — same id, same status — with `200 OK` instead of `201`, because nothing new was created; there is no `Location` on a replay. Requests without the header still create a new payment each time.

The payment id is generated **before** the bank call and sent as the bank's `Idempotency-Key` header on every authorization. A retry therefore reuses both the gateway payment id and the acquirer key, so even a bank that processed the first request but whose response was lost cannot authorize twice.

The key is **reserved in embedded H2 before the bank call**, in the same `payments` row that later holds the payment result. The single `PaymentsRepository` persists a small state machine: `PROCESSING → COMPLETED` on success; `PROCESSING → RETRYABLE → PROCESSING` on a retryable failure; `PROCESSING → FAILED` on a terminal one. The rule is inverted so only 4XX client errors are terminal: `PaymentRejectedException` (validation `400`) and `BankRequestInvalidException` (bank `400`) implement `NonRetryableFailure`; **everything else is retryable by default**, including a `503` bank outage and any unexpected `500` after the bank call. This matters because a `500` raised after authorization (response mapping, H2 write) still leaves a retry free to reuse the same payment id and reach the bank's real answer. The `RETRYABLE` row keeps the original payment id and the SHA-256 request fingerprint. A retry with the same key and body resumes the attempt, reusing that id and calling the bank with the same idempotency key; once it succeeds the row is `COMPLETED` and later retries replay the stored response with `200 OK` (the service carries a `replayed` flag to the controller so it can pick 200 vs 201). A marked terminal failure moves the row to `FAILED` and stores the original error response; a later retry with the same key and body replays that exact status and error body without calling the bank. A retry while the first attempt is still `PROCESSING` gets `409 IDEMPOTENCY_KEY_IN_PROGRESS` immediately instead of blocking a thread. Reusing a key with a different body gives `409 IDEMPOTENCY_KEY_CONFLICT` in any state. The raw PAN is never stored (only AES-GCM ciphertext) and CVV is never stored at all; the hash is only a conflict check, not a security control. H2 is embedded and in-memory, so state is per-process and lost on restart. See ADR-0005.

`status` is `Authorized` or `Declined` for terminal results. An invalid merchant request is rejected at the gateway boundary: no payment record is stored, the bank is never called, and the client gets `400` with `PAYMENT_REJECTED` (replayed for later retries with the same key). The bank's `authorization_code` is stored in the internal `PaymentRecord` but is deliberately absent from this response.

### `GET /payment/{id}`

- `200`: a `GetPaymentResponse` with the same fields as the POST response above (`id`, `status`, `cardNumberLastFour`, expiry, `currency`, `amount`).
- `404`: unknown id; `400`: path segment is not a UUID.

### Errors

Every error has one shape: `{"errorCode": "...", "message": "..."}`. The code is a stable machine-readable identifier; the HTTP status is mapped explicitly in `CommonExceptionHandler`, not stored in the enum. Validation failures return the first concrete field message; bank and internal failures return generic messages, with details only in server logs.

| `errorCode` | HTTP | Meaning |
| --- | --- | --- |
| `PAYMENT_REJECTED` | 400 | Merchant request failed validation; bank was not called |
| `IDEMPOTENCY_KEY_CONFLICT` | 409 | Idempotency key was reused with a different request body |
| `IDEMPOTENCY_KEY_IN_PROGRESS` | 409 | Earlier attempt with this key is still processing; retry shortly |
| `INVALID_PAYMENT_ID` | 400 | Path id is not a UUID |
| `MALFORMED_REQUEST` | 400 | Body is not valid JSON or field types are wrong |
| `UNAUTHENTICATED` | 401 | Missing or invalid bearer token |
| `FORBIDDEN` | 403 | Authenticated caller lacks `payment_read` or `payment_write` |
| `PAYMENT_NOT_FOUND` | 404 | No payment exists for the id |
| `BANK_REQUEST_INVALID` | 400 | Bank answered 400: the gateway-side request was invalid |
| `BANK_UNAVAILABLE` | 503 | Bank answered 5xx, timed out, or is unreachable; safe to retry |
| `UNEXPECTED_ERROR` | 500 | Last-resort handler; never exposes a stack trace |

## 4. Architecture

```text
HTTP request
  -> Spring Security resource server: BearerTokenAuthenticationFilter
       -> JwtDecoder                           (signature + exp via JWK set)
  -> PaymentGatewayController                  (HTTP mapping only)
  -> PaymentGatewayService                     (use-case orchestration)
       -> PaymentRequestValidator              (composite of small rules)
       -> PaymentGatewayProcessor              (all bank interaction)
            -> PaymentRequestMapper            (DTO -> bank wire format)
            -> BankClient / HttpBankClient     (port / HTTP adapter, Idempotency-Key = payment id)
            -> AuthorizationResult             (status + authorization_code)
       -> PaymentRecord                        (internal model with authorization code)
  -> PaymentsRepository                       (only repository: same payments row, id lookup,
                                               stores PaymentRecord + PROCESSING/COMPLETED/RETRYABLE/FAILED)
  -> PaymentResponseFactory                    (PaymentRecord -> public response, no auth code)
  -> CommonExceptionHandler + ErrorCode        (one error contract)

Cross-cutting: PaymentMetricsAspect (AOP)
  -> service package: outcome Counter, all-error Counter, span tags
  -> MeterRegistry (business counters only)
  -> Spring Boot auto: http.server.requests / http.client.requests (latency and volume)
  -> Tracer (Micrometer Tracing / OpenTelemetry bridge) adds payment.id / status / error tags
```

The service knows nothing about the bank's wire format, metrics, tracing or Spring Security. Authentication happens in the security chain before the controller; the service never sees the token or any claim. Mapping, HTTP and status translation live behind the processor; the processor returns an internal `AuthorizationResult`, the service builds an immutable `PaymentRecord` (with the authorization code) for the repository, and `PaymentResponseFactory` maps that record to either public DTO (`PostPaymentResponse` for creation, `GetPaymentResponse` for retrieval). Business counters and span tags are woven in by package-level pointcuts; latency and request volumes come from Spring Boot's automatic HTTP meters. Validation rules, storage, bank and clock are replaceable ports. Static helpers (`CardNumberMasker`, `CurrencyNormalizer`) stay pure functions instead of becoming dependency-injected beans.

Design principles used in the interview walkthrough:

- **SRP**: one reason to change per class — orchestration, validation, bank interaction, storage, error mapping and observability are separate.
- **OCP**: add a validation rule by implementing `PaymentValidationRule` and registering a bean; new statuses and exception types are tag values, not new counter fields; new service classes are instrumented automatically.
- **DIP / ports and adapters**: high-level code depends on interfaces where a real boundary exists (`BankClient`, `Clock`), all constructor-injected. Storage is one concrete repository backed by embedded H2 and Micrometer's `MeterRegistry` is used directly because the challenge allows a single metrics backend.
- **KISS / YAGNI**: no resolver bean for a one-line status mapping, no unused derived APIs, no abstraction added for a hypothetical second acquirer or Luhn check. The template's `PostPaymentRequest` and `GetPaymentResponse` remain in use; only genuinely dead code (`PaymentStatus.PROCESSING`, the redundant `ErrorCode.errorCode` field) was removed.
- **Explicit over implicit**: typed `BankProperties` / `PaymentProperties` instead of string `@Value`s; currency normalization in one place; HTTP status chosen in the handler, not hidden in `ErrorCode`.

**Concurrency.** The controller, validator, processor and service are stateless singletons. All persistent state is one embedded H2 table, `payments`, managed by a single `PaymentsRepository`: the payment id is its primary key and the optional client key is a unique column. `PaymentsRepository.begin` inserts the row with that unique key **before** any bank call, so exactly one concurrent request owns a key and starts the authorization; the others get `409 IDEMPOTENCY_KEY_IN_PROGRESS` immediately instead of blocking a thread or calling the bank (asserted by an 8-thread test with a deliberately slow bank). The `RETRYABLE → PROCESSING` transition is a conditional `UPDATE ... WHERE state = 'RETRYABLE'`, so two clients retrying at once still have a single owner. Different keys do not contend. Only 4XX client errors (marked `NonRetryableFailure`) move the row to `FAILED` and keep the error response; every other failure keeps the payment id as `RETRYABLE` for the next attempt. `PaymentRecord` is immutable, `PaymentsRepository.add` is an id-based `MERGE` that lists only payment columns so it cannot overwrite the idempotency state, and `RestTemplate` is thread-safe. H2 is embedded here, so this holds for one JVM; a multi-instance deployment needs a shared table (the same unique insert and conditional updates work there) plus a lease/TTL for stuck `PROCESSING` rows.

## 5. Security and data handling

- Every `/payment*` call is authenticated with an OAuth2 JWT validated locally against the configured JWK set, so there is no per-request introspection call. No custom claim is required and the token is never logged.
- The gateway does not store caller identity on the `PaymentRecord`; the payment id is the only lookup key.
- The PAN is stored in H2 only as AES-256-GCM ciphertext in `payments.encrypted_card_number` (a fresh 12-byte nonce per encryption, nonce prepended to the ciphertext, 128-bit auth tag). Responses and normal reads use only `cardNumberLastFour`, so no decryption happens on the API path. `CardDataCipher` is in `util`; the key comes from `PAYMENT_CARD_ENCRYPTION_KEY` with a dev-only default — production must set it.
- CVV is never stored, encrypted or otherwise: PCI DSS forbids retaining sensitive authentication data after authorization. It is used only for the bank call and discarded.
- `PaymentGatewayService.getCardNumberForReconciliation(id)` restores the PAN from ciphertext for back-office/dispute use. It is deliberately **not** mapped to an endpoint; a real deployment would audit it and gate it behind a separate role. See ADR-0006.
- The bank's `authorization_code` is kept in the internal `PaymentRecord` for reconciliation, but neither endpoint returns it.
- Logs mask the PAN as `****8877`, the HTTP adapter does not log bodies, and unexpected exceptions are not serialized to clients.
- Span tags are limited to low-cardinality, non-sensitive values (`payment.id`, `payment.status`, `processor.error`); PAN, CVV and `authorization_code` never enter logs, metrics or traces.
- Supported currencies and bank timeouts are validated/typed configuration; an invalid currency set fails at startup.

## 6. Observability

Observability is split into three complementary signals, as it should be: **logs**, **metrics** and **traces**.

**Logs and correlation**

- No custom filter: the tracing bridge writes `traceId` and `spanId` into MDC, and `logging.pattern.level` prints them on every line: `%5p [traceId=%X{traceId:-},spanId=%X{spanId:-}]`.
- Grep by `traceId` to follow one request; the same id is propagated to the bank and shown in Jaeger.
- Business events use a stable `event key=value` shape so they can be searched, not just read: `payment.idempotency.reserved`, `.replay`, `.completed`, `.retry`, `.retryable`, `.failed` (info) and `.conflict`, `.in_progress` (warn), each with `key`/`id`/`idempotency_state`; plus `payment.processed`, `payment.rejected`. Every idempotency branch logs the key, so grep by key to replay a whole attempt. The fingerprint is never logged because it is derived from PAN/CVV.
- Deliberately absent from logs: full PAN, CVV, expiry, `authorization_code`. `payment.processed` carries only id, status, currency, amount and a masked last four; expiry is stored in `PaymentRecord` for reconciliation but is cardholder data with no troubleshooting value, so it is never printed.

**Tracing**

- Dependencies: `io.micrometer:micrometer-tracing-bridge-otel` and `io.opentelemetry:opentelemetry-exporter-otlp`. Spring Boot 3 auto-instruments MVC requests and `RestTemplate`, creating a server span and a client span for the bank call, and propagates W3C `traceparent`/`tracestate`.
- `management.tracing.propagation.type=w3c`, sampling is `1.0` for local development, and `management.otlp.tracing.endpoint=http://localhost:4318/v1/traces` points at Jaeger (or any OTLP collector). Lower sampling, ideally tail-based, in production.
- `PaymentMetricsAspect` injects Micrometer's `Tracer` and adds non-sensitive tags to the active span: `payment.id`, `payment.status`, `processor.error`, `payment.error`. Business classes still contain zero tracing code.
- Jaeger UI: <http://localhost:16686>, service `payment-gateway`. The Mountebank simulator ignores `traceparent` but the client span still records the bank call's duration and status.

**Metrics**

We only define counters the framework cannot infer:

- `payment.gateway.outcome{status}` — terminal result counts (`Authorized`, `Declined`), counted in the service layer for `processPayment` only so GETs are not double-counted.
- `payment.gateway.error{error}` — every service-layer exception, tagged with the exception class (`PaymentRejectedException`, `EventProcessingException`, `BankUnavailableException`, `BankRequestInvalidException`, and any unexpected exception). Filter by tag to isolate a business failure, e.g. validation rejection or unknown id.

Spring Boot auto-instruments MVC and `RestTemplate`, so latency and request volume need no custom code:

- `http.server.requests{method,uri,status,outcome}` — every gateway request, including payment endpoints.
- `http.client.requests` — the bank call made by `RestTemplate`.
- `jvm.*`, `process.*`, `system.cpu.*` — standard Actuator meters.

Actuator exposes `health`, `info` and `metrics`. Examples:

```bash
curl http://localhost:8090/actuator/metrics
curl http://localhost:8090/actuator/metrics/payment.gateway.outcome
curl 'http://localhost:8090/actuator/metrics/http.server.requests?tag=uri:/payment'
```

MDC uses `ThreadLocal`; asynchronous dispatch would require explicit context propagation (for example a `TaskDecorator`). Tests disable sampling via `src/test/resources/application.properties`, so no spans are exported during CI.

## 7. Tests

`./gradlew test` runs **90 tests in 12 suites** (89 active plus one skipped documentation snapshot generator), all passing, with no Docker dependency:

- `PaymentGatewayControllerTest`: HTTP contract, wire format, error codes, bank 400/503 split, masked responses, authorization code stored internally but never exposed, the bank `Idempotency-Key` header, and idempotency (same key replays the first id, different body or a still-running attempt gets `409`, different/missing keys create new payments, a retryable bank failure reuses the payment id, and a terminal bank error is replayed on retry without another bank call).
- `BankClientTest` (`MockRestServiceServer`): exact bank request JSON, the `Idempotency-Key` header, and HTTP-to-exception mapping.
- `PaymentGatewayProcessorTest`: request translation, bank idempotency key propagation, authorization/decline mapping, failure propagation.
- Rule and validator tests: all field boundaries, including fixed-clock expiry tests.
- `PaymentGatewayServiceTest`: orchestration with mocked collaborators and real H2 state, record-to-response mapping on both endpoints, one bank call per distinct idempotency key, conflict detection, `RETRYABLE` vs `FAILED` outcomes with the error response replayed, an unexpected 500 after the bank call treated as retryable with the payment id reused, and eight concurrent requests with one key producing one bank call plus seven `IDEMPOTENCY_KEY_IN_PROGRESS` rejections; verifies the PAN is stored as ciphertext and round-trips through reconciliation.
- `PaymentsRepositoryTest`: full payment record round trip in H2 (encrypted PAN field, unknown ids, id-based replacement) plus PROCESSING/RETRYABLE/COMPLETED/FAILED transitions, success and failure response restoration, conflict/in-progress rejection, two concurrent retries competing for one RETRYABLE key, and the shared-row invariant (writing payment columns keeps the reservation).
- `CardDataCipherTest`: AES-GCM round trip, unique nonce per encryption, tamper detection, wrong-key rejection, and AES-256 key-length validation.
- `PaymentMetricsAspectTest`: service-layer outcome counter (creation only), all-error counter by exception type, and span tags (`payment.id`, `payment.status`, `processor.error`, `payment.error`), asserted against a `SimpleMeterRegistry` without an AOP proxy.
- `SecurityIntegrationTest`: missing/invalid tokens return 401 before the bank call, `payment_write` is required to create a payment, `payment_read` to read one, and a token without the required role gets 403 without calling the bank.

## 8. Technical documentation

- [`docs/openapi.yaml`](docs/openapi.yaml) — checked-in OpenAPI 3.0.1 snapshot with the Bearer JWT scheme, field constraints and the error responses. Regenerate after changing the API:

  ```bash
  ./gradlew generateOpenApiDocs
  ```

  The file is written from the running Spring context; do not edit it by hand. The live equivalents are `/v3/api-docs` and `/swagger-ui/index.html`.
- [`docs/adr/`](docs/adr/) — six short architecture decision records covering authentication, storage, observability, validation, and the API status code with idempotency. Add a new record when a non-obvious choice is made.
