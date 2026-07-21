CREATE TABLE IF NOT EXISTS idempotency_keys (
                                                id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id              UUID NOT NULL,
    idempotency_key      VARCHAR(255) NOT NULL,
    request_hash         VARCHAR(64) ,   -- SHA-256 of the request body, detects key reuse with a different payload
    status               VARCHAR(20) NOT NULL,   -- PENDING | COMPLETED
    response_status_code INT,
    response_body        TEXT,
    created_at           TIMESTAMP NOT NULL DEFAULT NOW()
    );

CREATE UNIQUE INDEX IF NOT EXISTS idx_idempotency_user_key
    ON idempotency_keys (user_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_idempotency_created_at
    ON idempotency_keys (created_at);
