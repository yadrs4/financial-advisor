-- transactions table only

CREATE TABLE IF NOT EXISTS transactions (
    id                    UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id               UUID          NOT NULL,   -- FK reference, no REFERENCES constraint
    description           VARCHAR(255)  NOT NULL,
    amount                DECIMAL(10,2) NOT NULL CHECK (amount > 0),
    type                  VARCHAR(10)   NOT NULL CHECK (type IN ('EXPENSE', 'INCOME')),
    category              VARCHAR(30)   NOT NULL DEFAULT 'PENDING',
    categorization_status VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    date                  DATE          NOT NULL,
    notes                 TEXT,
    created_at            TIMESTAMP     NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMP     NOT NULL DEFAULT NOW()
    );

CREATE INDEX IF NOT EXISTS idx_transactions_user_category_date
    ON transactions(user_id, category, date);

CREATE INDEX IF NOT EXISTS idx_transactions_user_date
    ON transactions(user_id, date DESC);


CREATE TABLE IF NOT EXISTS plaid_items (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID NOT NULL UNIQUE,
    access_token  TEXT NOT NULL,
    item_id       VARCHAR(255) NOT NULL,
    status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    sync_cursor   TEXT,
    created_at    TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMP NOT NULL DEFAULT NOW()
    );