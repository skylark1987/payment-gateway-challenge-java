-- One row per payment attempt. The id is generated before the bank call and doubles as the
-- idempotency key sent to the bank; idempotency_key is the client's mandatory key.
CREATE TABLE IF NOT EXISTS payments (
    id                     VARCHAR(36) PRIMARY KEY,
    idempotency_key        VARCHAR(255) NOT NULL UNIQUE,
    request_fingerprint    VARCHAR(64),
    idempotency_state      VARCHAR(16),
    retry_count            INT NOT NULL DEFAULT 0,
    next_retry_at          TIMESTAMP NULL,
    error_code             VARCHAR(64),
    payment_status         VARCHAR(16) DEFAULT 'Pending',
    authorization_code     VARCHAR(255),
    card_number_last_four  INT,
    encrypted_card_number  CLOB,
    encrypted_cvv          CLOB,
    expiry_month           INT,
    expiry_year            INT,
    currency               VARCHAR(3),
    amount                 INT
);
