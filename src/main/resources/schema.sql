-- One row per payment attempt. The id is generated before the bank call and doubles as the
-- idempotency key sent to the bank; idempotency_key is the client's optional key.
CREATE TABLE IF NOT EXISTS payments (
    id                     VARCHAR(36) PRIMARY KEY,
    idempotency_key        VARCHAR(255) UNIQUE,
    request_fingerprint    VARCHAR(64),
    state                  VARCHAR(16),
    response_json          CLOB,
    status                 VARCHAR(16),
    authorization_code     VARCHAR(255),
    card_number_last_four  INT,
    encrypted_card_number  CLOB,
    expiry_month           INT,
    expiry_year            INT,
    currency               VARCHAR(3),
    amount                 INT
);
