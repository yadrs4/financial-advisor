-- V1__create_tables.sql

CREATE TABLE IF NOT EXISTS budget_goals (
    id                UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id           VARCHAR(255)   NOT NULL,
    category          VARCHAR(50)    NOT NULL,
    limit_amount      NUMERIC(10, 2) NOT NULL,
    warning_threshold INT            NOT NULL DEFAULT 80,
    created_at        TIMESTAMP      NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_user_category UNIQUE (user_id, category)
    );

CREATE TABLE IF NOT EXISTS spend_summary (
    id          UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     VARCHAR(255)   NOT NULL,
    category    VARCHAR(50)    NOT NULL,
    month       VARCHAR(7)     NOT NULL,
    total_spent NUMERIC(10, 2) NOT NULL DEFAULT 0,
    updated_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_spend_summary UNIQUE (user_id, category, month)
    );

CREATE TABLE IF NOT EXISTS spend_events (
    transaction_id  UUID           PRIMARY KEY,
    user_id         VARCHAR(255)   NOT NULL,
    category        VARCHAR(50)    NOT NULL,
    month           VARCHAR(7)     NOT NULL,
    amount          NUMERIC(10, 2) NOT NULL,
    processed_at    TIMESTAMP      NOT NULL DEFAULT NOW()
    );

CREATE INDEX IF NOT EXISTS idx_budget_goals_user_id        ON budget_goals (user_id);
CREATE INDEX IF NOT EXISTS idx_spend_summary_user_month    ON spend_summary (user_id, month);
CREATE INDEX IF NOT EXISTS idx_spend_summary_user_category ON spend_summary (user_id, category, month);
CREATE INDEX IF NOT EXISTS idx_spend_events_user_month     ON spend_events (user_id, month);
CREATE INDEX IF NOT EXISTS idx_spend_events_user_category  ON spend_events (user_id, category, month);