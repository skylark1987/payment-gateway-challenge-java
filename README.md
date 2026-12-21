# Payment Gateway Challenge (Java)

An implementation of the Checkout.com engineering assessment: validate a merchant's card payment, ask the acquiring bank simulator to authorize it, store the terminal result in embedded H2, and expose it for later retrieval. The core solution is deliberately small; the extra layers (metrics, tracing, authentication) are interview material and are called out explicitly below.

Business metrics, OpenTelemetry tracing, OAuth2/JWT bearer-token authentication with client-role authorization and mandatory `Idempotency-Key` retries go beyond the baseline. They are documented below; none changes the core payment payload when the token is valid.

## 1. Architecture at a glance

Component boundaries and the cross-cutting concerns that wrap them:

```mermaid
flowchart TD
    Client --> Security["Spring Security<br/>JWT verify + role check"]
    Security --> Controller["PaymentGatewayController<br/>HTTP mapping only"]
    Controller --> Service["PaymentGatewayService<br/>key, validation, reservation, replay, GET"]
    Service --> Validator["PaymentRequestValidator<br/>ordered small rules"]
    Service --> Processor["PaymentGatewayProcessor<br/>authorize + outcome + worker retry"]
    Processor --> HttpClient["HttpBankClient<br/>timeouts, 400/503 mapping"]
    HttpClient -->|"POST /payments + Idempotency-Key = payment id"| Bank["Bank simulator :8080"]
    Service --> Repository["PaymentsRepository<br/>payment + idempotency columns<br/>PROCESSING → COMPLETED / RETRYABLE / FAILED"]
    Processor --> Repository
    Repository --> Payments[("payments table<br/>embedded H2")]
    Service --> Response["PaymentResponseFactory<br/>masked public DTOs"]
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

    Client->>Security: POST /payment + Bearer JWT + mandatory Idempotency-Key
    Security->>Security: verify JWT via JWK set, check payment_write
    Security->>Controller: authenticated request
    Controller->>Service: processPayment(request, idempotencyKey)
    alt key missing or blank
        Service-->>Client: 400 IDEMPOTENCY_KEY_REQUIRED (nothing reserved)
    else key completed
        Note over Repository,Service: COMPLETED row rebuilds PaymentRecord, service maps it via PaymentResponseFactory
        Service-->>Controller: replayed response + replayed=true (same id, no bank call)
        Controller-->>Client: 200 OK with the original response (no new resource)
    else key still processing
        Service-->>Client: 409 IDEMPOTENCY_KEY_IN_PROGRESS (retry shortly)
    else new key
        Service->>Validator: validate(request)
        alt validation fails
            Validator-->>Service: first rule error
            Note over Service: count error by exception class
            Service-->>Client: 400 PAYMENT_REJECTED (bank not called)
        else validation passes
            Validator-->>Service: ok
            Service->>Processor: authorize(key, paymentId, request)
            Processor->>Bank: POST /payments + Idempotency-Key = paymentId
            alt bank answers 200
                Bank-->>Processor: authorized true or false
                Processor->>Repository: complete(key, record, auth code)
                Processor-->>Service: PaymentRecord
                Service-->>Controller: PostPaymentResponse (create) / GetPaymentResponse (read)
                Controller-->>Client: 201 Created with Location, id, status and masked last four
            else bank answers 503 (retryable)
                Bank-->>Processor: error response
                Note over Processor: H2 row becomes RETRYABLE, payment id is kept
                Processor-->>Service: BankUnavailableException
                Service-->>Client: 503 BANK_UNAVAILABLE
                Client->>Service: retry with same Idempotency-Key + body
                Note over Service: RETRYABLE is worker-owned → 409, client does not claim
                Note over Service: PaymentRetryWorker later claims RETRYABLE → PROCESSING, same payment id sent to bank
                Client->>Service: retry after the worker completed
                Note over Service,Repository: COMPLETED row rebuilt into a record and mapped to a response, 200
            else bank answers 400 (terminal)
                Bank-->>Processor: error response
                Processor-->>Service: BankRequestInvalidException
                Note over Processor: H2 row becomes FAILED with only the error code stored
                Service-->>Client: 400 BANK_REQUEST_INVALID
                Client->>Service: retry with same Idempotency-Key + body
                Note over Service: FAILED replays the stored error code, bank is not called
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

The `Location` header points at the created resource (only on `201`). The `Idempotency-Key` header is **mandatory**: generate one key per shopper attempt (for example an order id). A missing or blank key is rejected with `400 IDEMPOTENCY_KEY_REQUIRED` before anything is reserved. A repeated request with the same key rebuilds the first response from the stored payment row — same id, same status — with `200 OK` instead of `201`, because nothing new was created; there is no `Location` on a replay. No response body is persisted: the row holds payment columns (or an error code) and the service maps them through `PaymentResponseFactory`.

The payment id is generated by the repository at reservation, **before** the bank call, and sent as the bank's `Idempotency-Key` header on every authorization. A retry therefore reuses both the gateway payment id and the acquirer key, so even a bank that processed the first request but whose response was lost cannot authorize twice.

The key is **reserved in embedded H2 before the bank call**, in the same `payments` row that later holds the payment result. The single `PaymentsRepository` persists a small state machine: `PROCESSING → COMPLETED` on success; `PROCESSING → RETRYABLE → PROCESSING` on a retryable failure; `PROCESSING → FAILED` on a terminal one. The rule is inverted so only 4XX client errors are terminal: `PaymentRejectedException` (validation `400`) and `BankRequestInvalidException` (bank `400`) implement `NonRetryableFailure`; **everything else is retryable by default**, including a `503` bank outage and any unexpected `500` after the bank call, until `payment.retry.max-attempts` background retries are exhausted and the row becomes `FAILED` with `RETRY_EXHAUSTED`. This matters because a `500` raised after authorization (response mapping, H2 write) still leaves a retry free to reuse the same payment id and reach the bank's real answer. The `RETRYABLE` row keeps the original payment id and the SHA-256 request fingerprint. The background worker is the **only** actor that claims a `RETRYABLE` row (`RETRYABLE → PROCESSING`), reusing that id and calling the bank with the same idempotency key; once it succeeds the row is `COMPLETED` and later retries replay a response rebuilt from the row's payment columns with `200 OK` (the service carries a `replayed` flag to the controller so it can pick 200 vs 201). A marked terminal failure moves the row to `FAILED` and stores `Rejected` plus its `ErrorCode` name; a later retry with the same key and body throws `ReplayedFailureException` and gets the code's default `400` response without calling the bank. A client retry while the first attempt is `PROCESSING` **or** `RETRYABLE` gets `409 IDEMPOTENCY_KEY_IN_PROGRESS` immediately — the client never claims a row, so there is no client/worker race — and it should come back after the worker has finished. Reusing a key with a different body gives `409 IDEMPOTENCY_KEY_CONFLICT` in any state. Both entry points — the client request and the background worker — go through one `PaymentGatewayProcessor.authorize` path, so bank authorization, record storage, completion and failure routing are implemented once (validation stays on the client path only, because a retry reuses an already-validated snapshot); the worker only differs in that it continues to the next row after a failure.

Retries do not depend on the client staying connected: at reservation time the row also stores an encrypted snapshot of everything needed to rebuild the bank request (PAN and CVV both AES-GCM ciphertext, plus expiry, currency and amount). A background worker (`PaymentRetryWorker`, enabled by `payment.retry.enabled`) calls `PaymentGatewayProcessor.retryPendingPayments()`, which atomically claims each `RETRYABLE` row (conditional `RETRYABLE → PROCESSING` update) and rebuilds the request from the snapshot. Each claim increments `retry_count`; the following transient failure persists `next_retry_at` using the same exponential-jitter math for that specific payment, so only due rows are claimed and the schedule survives a restart. The worker is now a plain `@Scheduled(fixedDelayString = "${payment.retry.interval-ms:5000}")` task: each pass runs to completion before the next countdown starts, so passes never overlap, and there is no global pass backoff that could delay one payment because another row was busy. Equal jitter keeps every delay in `[ceiling/2, ceiling]` so rows that failed on the same beat are spread out; `payment.retry.jitter-ratio=0` makes it deterministic. The client never claims a row, so there is a single contender per row and no client/worker race; two concurrent worker passes still compete safely through the conditional update, with only one winning each row. The PAN is encrypted once at reservation and stays in that row; `complete()` only writes the bank outcome, so it is never stored in cleartext. CVV is retained **only** as ciphertext in that snapshot to support autonomous retry — a deliberate relaxation of the usual "never retain sensitive authentication data" rule, acceptable in this in-memory exercise but something a production system would replace with a short-lived, audited store. The fingerprint is only a conflict check, not a security control. H2 is embedded and in-memory, so state is per-process and lost on restart. See ADR-0005.

`status` is `Pending` while the row is reserved or waiting for a worker retry, then `Authorized` or `Declined` for terminal bank results, or `Rejected` for a terminal gateway failure. An invalid merchant request is rejected at the gateway boundary: the bank is never called and the client gets `400` with `PAYMENT_REJECTED` (later retries with the same key replay the error code with its default message, not the original field text). The bank's `authorization_code` is stored in the `payments` row but is deliberately absent from this response.

### `GET /payment/{id}`

- `200`: a `GetPaymentResponse` with the same fields as the POST response above (`id`, `status`, `cardNumberLastFour`, expiry, `currency`, `amount`). An existing id always returns a body: `Pending` before the outcome, then the terminal status.
- `404`: unknown id; `400`: path segment is not a UUID.

### Errors

Every error has one shape: `{"errorCode": "...", "message": "..."}`. The code is a stable machine-readable identifier; the HTTP status is mapped explicitly in `CommonExceptionHandler`, not stored in the enum. Validation failures return the first concrete field message; bank and internal failures return generic messages, with details only in server logs. Replayed terminal failures store only the code in H2, so their message is the code's default rather than the original validation text.

| `errorCode` | HTTP | Meaning |
| --- | --- | --- |
| `PAYMENT_REJECTED` | 400 | Merchant request failed validation; bank was not called |
| `IDEMPOTENCY_KEY_REQUIRED` | 400 | The mandatory `Idempotency-Key` header is missing or blank |
| `IDEMPOTENCY_KEY_CONFLICT` | 409 | Idempotency key was reused with a different request body |
| `IDEMPOTENCY_KEY_IN_PROGRESS` | 409 | Earlier attempt with this key is still processing or awaiting the worker; retry shortly |
| `INVALID_PAYMENT_ID` | 400 | Path id is not a UUID |
| `MALFORMED_REQUEST` | 400 | Body is not valid JSON or field types are wrong |
| `UNAUTHENTICATED` | 401 | Missing or invalid bearer token |
| `FORBIDDEN` | 403 | Authenticated caller lacks `payment_read` or `payment_write` |
| `PAYMENT_NOT_FOUND` | 404 | No payment exists for the id |
| `BANK_REQUEST_INVALID` | 400 | Bank answered 400: the gateway-side request was invalid |
| `BANK_UNAVAILABLE` | 503 | Bank answered 5xx, timed out, or is unreachable; safe to retry |
| `RETRY_EXHAUSTED` | 400 | Background retry budget was used up without a terminal bank answer |
| `UNEXPECTED_ERROR` | 500 | Last-resort handler; never exposes a stack trace |

## 4. Architecture

```text
HTTP request
  -> Spring Security resource server: BearerTokenAuthenticationFilter
       -> JwtDecoder                           (signature + exp via JWK set)
  -> PaymentGatewayController                  (HTTP mapping only)
  -> PaymentGatewayService                     (key required, validation, reservation/replay, GET)
       -> PaymentRequestValidator              (composite of small rules)
       -> PaymentResponseFactory               (PaymentRecord -> public response, no auth code)
  -> PaymentGatewayProcessor                   (authorize + record storage + worker retry)
       -> PaymentRequestMapper                 (DTO -> bank wire format)
       -> BankClient / HttpBankClient           (port / HTTP adapter, Idempotency-Key = payment id)
       -> PaymentRecord                        (internal model: status + authorization_code + masked card; no PAN / CVV)
  -> PaymentsRepository                       (only repository: same payments row, id lookup,
                                               generates payment id, owns the state machine;
                                               stores payment columns or an error code, no response)
  -> CommonExceptionHandler + ErrorCode        (one error contract)
  -> PaymentRetryWorker                        (@Scheduled fixed-delay retry pass)
       -> RetryBackoff                         (per-record next_retry_at with jitter)

Cross-cutting: PaymentMetricsAspect (AOP)
  -> service package: outcome Counter, all-error Counter, span tags
  -> MeterRegistry (business counters only)
  -> Spring Boot auto: http.server.requests / http.client.requests (latency and volume)
  -> Tracer (Micrometer Tracing / OpenTelemetry bridge) adds payment.id / status / error tags
```

The services know nothing about the bank's wire format, metrics, tracing or Spring Security. Authentication happens in the security chain before the controller; the service never sees the token or any claim. Validation stays on the client path in `PaymentGatewayService` (a retry reuses an already-validated snapshot); `PaymentGatewayProcessor` owns the bank call and builds an immutable `PaymentRecord` (status, authorization code, masked card) that it hands to the repository. The processor also drives the background retry pass. `PaymentGatewayService` uses `PaymentResponseFactory` to map that record to either public DTO (`PostPaymentResponse` for creation, `GetPaymentResponse` for retrieval); no response is persisted in H2. Business counters and span tags are woven into the client-facing service only; latency and request volumes come from Spring Boot's automatic HTTP meters. Validation rules, storage, bank and clock are replaceable ports. Static helpers (`CardNumberMasker`, `CurrencyNormalizer`) stay pure functions instead of becoming dependency-injected beans.

The public DTOs are **contract-first**: `src/main/resources/openapi/payment-gateway.yaml` is the source of truth and `openapi-generator` produces `PostPaymentRequest`, `PostPaymentResponse`, `GetPaymentResponse` and `ErrorResponse` at build time. The generated request carries the schema constraints (`@NotNull`, `@Pattern`, `@Min`, `@Max`) that the composite validator runs before the business rules; those schema constraints are the only place field shape/format is checked, so no duplicate Java rules remain for PAN, CVV, amount, month/year bounds or currency format. `format: password` on PAN/CVV keeps them out of `toString()`. `importMappings` points `PaymentStatus` and `ErrorCode` at the hand-written enums, so the state machine and error mapping keep using the same types. Only models are generated — the controller, service and worker stay hand-written so the ErrorCode contract, idempotency state machine and background retry are untouched. Swagger UI serves the same spec file, so the docs cannot drift from the compiled models.

The **bank simulator DTOs** are contract-first too, but from a separate spec because the bank is an external service: `src/main/resources/openapi/bank-simulator.yaml` generates `BankPaymentRequest` and `BankPaymentResponse` into the dedicated `com.checkout.payment.gateway.bank.model` package via a second `openApiGenerateBank` task. Keeping them in their own package makes it explicit which wire format belongs to whom. `format: password` on the bank request's PAN/CVV masks them in `toString()`, and bean validation is off there because the gateway validates at its own edge and sends the bank what it already checked. The controller/mapper/client import these generated models instead of hand-written records.

Design principles used in the interview walkthrough:

- **SRP**: one reason to change per class — orchestration, validation, bank interaction, storage, error mapping and observability are separate.
- **OCP**: add a business validation rule by implementing `PaymentValidationRule` and registering a bean (schema shape belongs in the spec instead); new statuses and exception types are tag values, not new counter fields; internal collaborators can be added without changing the measured API surface.
- **DIP / ports and adapters**: high-level code depends on interfaces where a real boundary exists (`BankClient`, `Clock`), all constructor-injected. Storage is one concrete repository backed by embedded H2 and Micrometer's `MeterRegistry` is used directly because the challenge allows a single metrics backend.
- **KISS / YAGNI**: no resolver bean for a one-line status mapping, no unused derived APIs, no abstraction added for a hypothetical second acquirer or Luhn check. The template's `PostPaymentRequest` and `GetPaymentResponse` remain in use; only genuinely dead code (`PaymentStatus.PROCESSING`, the redundant `ErrorCode.errorCode` field) was removed.
- **Explicit over implicit**: typed `BankProperties` / `PaymentProperties` instead of string `@Value`s; currency normalization in one place and configured codes validated as payable ISO 4217 via `CurrencySupport`; HTTP status chosen in the handler, not hidden in `ErrorCode`.

**Concurrency.** The controller, validator, processor and service are stateless singletons. All persistent state is one embedded H2 table, `payments`, managed by a single `PaymentsRepository`: the payment id is its primary key and the mandatory client key is a unique column. `PaymentsRepository.begin` inserts the row with that unique key **before** any bank call, so exactly one concurrent request owns a key and starts the authorization; the others get `409 IDEMPOTENCY_KEY_IN_PROGRESS` immediately instead of blocking a thread or calling the bank (asserted by an 8-thread test with a deliberately slow bank). The `RETRYABLE → PROCESSING` transition is a conditional `UPDATE ... WHERE state = 'RETRYABLE'`, so two worker passes racing on the same row still have a single owner; clients never claim a retryable row. Different keys do not contend. Only 4XX client errors (marked `NonRetryableFailure`) move the row to `FAILED` and keep only the error code; every other failure keeps the payment id as `RETRYABLE` for the next attempt. `PaymentRecord` is immutable, and `PaymentsRepository.complete` is a conditional `UPDATE ... WHERE state = 'PROCESSING'` that writes only the payment outcome columns plus the terminal state, so a late bank response cannot overwrite a row claimed by another attempt. `RestTemplate` is thread-safe. H2 is embedded here, so this holds for one JVM; a multi-instance deployment needs a shared table (the same unique insert and conditional updates work there) plus a lease/TTL for stuck `PROCESSING` rows.

## 5. Security and data handling

- Every `/payment*` call is authenticated with an OAuth2 JWT validated locally against the configured JWK set, so there is no per-request introspection call. No custom claim is required and the token is never logged.
- The gateway does not store caller identity on the `PaymentRecord`; the payment id is the only lookup key.
- The PAN is stored in H2 only as AES-256-GCM ciphertext in `payments.encrypted_card_number`, written once with the reservation snapshot before the bank call (a fresh 12-byte nonce per encryption, nonce prepended to the ciphertext, 128-bit auth tag). Responses and normal reads use only `cardNumberLastFour`, so no decryption happens on the API path. `CardDataCipher` is in `util`; the key comes from `PAYMENT_CARD_ENCRYPTION_KEY` with a dev-only default — production must set it.
- CVV appears in no log, metric, span or public response. It is retained only as AES-GCM ciphertext in the idempotency reservation snapshot so a background worker can rebuild the bank request for a timeout retry — a deliberate relaxation of the usual PCI DSS "never retain sensitive authentication data after authorization" rule, made for autonomous retries in this in-memory exercise. A production system would use a short-lived, audited store instead.
- The PAN is restored from ciphertext in memory only when rebuilding a bank request for a worker retry; no service method or endpoint exposes decrypted PAN to callers. A real back-office/dispute flow would add an audited, role-gated helper. See ADR-0006.
- The bank's `authorization_code` is carried on the internal `PaymentRecord` for reconciliation and written to the `payments.authorization_code` column; the response mapper never copies it, so neither endpoint returns it.
- Logs mask the PAN as `****8877`, the HTTP adapter does not log bodies, and unexpected exceptions are not serialized to clients.
- Span tags are limited to low-cardinality, non-sensitive values (`payment.id`, `payment.status`, `processor.error`); PAN, CVV and `authorization_code` never enter logs, metrics or traces.
- The gateway accepts at most three configured currency codes; each is validated as a payable ISO 4217 entry via `CurrencySupport` at startup (funds, precious metals and codes without a minor unit are rejected). Bank timeouts are typed configuration.

## 6. Observability

Observability is split into three complementary signals, as it should be: **logs**, **metrics** and **traces**.

**Logs and correlation**

- No custom filter: the tracing bridge writes `traceId` and `spanId` into MDC, and `logging.pattern.level` prints them on every line: `%5p [traceId=%X{traceId:-},spanId=%X{spanId:-}]`.
- Grep by `traceId` to follow one request; the same id is propagated to the bank and shown in Jaeger.
- Business events use a stable `event key=value` shape so they can be searched, not just read: `payment.idempotency.reserved`, `.replay`, `.completed`, `.retry`, `.retry_claimed`, `.failed` (info) and `.conflict`, `.in_progress` (warn), each with `key`/`id`/`idempotency_state`; plus `payment.processed`, `payment.rejected`, `payment.retry.completed`/`.failed` and `payment.retry.pass`. Every idempotency branch logs the key, so grep by key to replay a whole attempt. The fingerprint is never logged because it is derived from PAN/CVV.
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

`./gradlew test` runs **123 tests in 15 suites**, all passing, with no Docker dependency:

- `PaymentGatewayControllerTest`: HTTP contract, wire format, error codes, bank 400/503 split, masked responses, authorization code stored internally but never exposed, the bank `Idempotency-Key` header, schema-invalid bodies including missing required fields, pending GET responses, and idempotency (same key replays the first id, different body or a still-running attempt gets `409`, different/missing keys create new payments, a retryable bank failure makes the client retry get `409` until the worker completes with the same payment id, and a terminal bank error is replayed on retry without another bank call).
- `BankClientTest` (`MockRestServiceServer`): exact bank request JSON, the `Idempotency-Key` header, and HTTP-to-exception mapping.
- `PaymentGatewayProcessorTest`: request translation, bank idempotency key propagation, authorization/decline mapping, failure propagation. The service test drives the full `authorize`/retry path with H2 and a stubbed bank boundary.
- `RetryBackoffTest`: stateless exponential `delayFor(retryNumber)` with cap, jitter band at a grown level, deterministic zero-jitter mode, invalid retry number, and invalid configuration.
- Rule and validator tests: all field boundaries, including fixed-clock expiry and the configured-currency allowlist. The composite validator runs the generated bean-validation constraints first (mapped to the stable API messages) and then the two business rules a schema cannot express (future expiry, configured currency).
- `PaymentPropertiesTest`: normalized codes, the three-code limit, malformed codes, and non-payable ISO entries rejected at startup.
- `CurrencySupportTest`: ISO 4217 resolution, non-two-decimal minor units, unknown/null codes, and non-payable entries (`XXX`, `XAU`, `BOV`).
- `OpenApiSpecificationTest`: guards the public contract that drives generation — both endpoints, request validation rules and password masking, the mandatory `Idempotency-Key`, the full error-code enum, and the status `$ref`.
- `BankContractTest`: guards the bank simulator contract — the `/payments` endpoint with its `Idempotency-Key`, the request/response fields, password masking, and that the generated models live in the dedicated `bank.model` package with PAN/CVV masked in `toString()`.
- `PaymentGatewayServiceTest`: orchestration with mocked collaborators and real H2 state, record-to-response mapping on both endpoints, one bank call per distinct idempotency key, conflict detection, `RETRYABLE` vs `FAILED` outcomes with the error response replayed, a client retry of a retryable key getting `409` before the worker completes, an unexpected 500 after the bank call treated as retryable with the payment id reused, and eight concurrent requests with one key producing one bank call plus seven `IDEMPOTENCY_KEY_IN_PROGRESS` rejections; verifies the PAN is stored as ciphertext and round-trips to plaintext. It also covers background retry: a timeout leaves a retryable row with an encrypted snapshot, the worker rebuilds an equivalent request (PAN/CVV restored) and reuses the payment id, a terminal 4XX during the worker pass moves the row to `FAILED`, and the CVV is only ever stored as ciphertext.
- `PaymentsRepositoryTest`: full payment record round trip in H2 (encrypted PAN field, pending and unknown ids, id-based replacement) plus PROCESSING/RETRYABLE/COMPLETED/FAILED transitions, success and failure response restoration, conflict/in-progress rejection (a client retry of a RETRYABLE key is rejected and only the worker claims it), two concurrent worker claims competing for one RETRYABLE key, snapshot persistence, `retry_count` increments on claim, `next_retry_at` filtering, and the shared-row invariant (writing payment columns keeps the reservation).
- `CardDataCipherTest`: AES-GCM round trip, unique nonce per encryption, tamper detection, wrong-key rejection, and AES-256 key-length validation.
- `PaymentMetricsAspectTest`: service-layer outcome counter (creation only), all-error counter by exception type, and span tags (`payment.id`, `payment.status`, `processor.error`, `payment.error`), asserted against a `SimpleMeterRegistry` without an AOP proxy.
- `SecurityIntegrationTest`: missing/invalid tokens return 401 before the bank call, `payment_write` is required to create a payment, `payment_read` to read one, and a token without the required role gets 403 without calling the bank.

## 8. Technical documentation

- [`src/main/resources/openapi/payment-gateway.yaml`](src/main/resources/openapi/payment-gateway.yaml) — the **hand-maintained OpenAPI 3.0.3 contract** and single source of truth for the wire format: paths, schemas, field constraints, examples, and error responses. Request/response DTOs are generated from it at build time (`./gradlew openApiGenerate`, wired into `compileJava`); never edit the generated classes under `build/generated/`. Change the API by editing the spec and letting generation regenerate the models. Swagger UI is pointed at this same file via `springdoc.swagger-ui.url=/openapi/payment-gateway.yaml`, so the live docs are the contract the code is compiled against.
- [`src/main/resources/openapi/bank-simulator.yaml`](src/main/resources/openapi/bank-simulator.yaml) — the **bank simulator's wire contract**, kept separate because it is an external service. `./gradlew openApiGenerateBank` (also wired into `compileJava`) generates `BankPaymentRequest`/`BankPaymentResponse` into `com.checkout.payment.gateway.bank.model`.
- [`docs/adr/`](docs/adr/) — seven short architecture decision records covering authentication, storage, observability, validation, the API status code with idempotency, and the contract-first OpenAPI choice. Add a new record when a non-obvious choice is made.
