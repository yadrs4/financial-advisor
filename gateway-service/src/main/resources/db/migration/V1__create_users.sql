CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE IF NOT EXISTS users (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    email         VARCHAR(255) NOT NULL UNIQUE,
    full_name     VARCHAR(100) NOT NULL,
    phone_number  VARCHAR(20),
    currency      VARCHAR(3)   NOT NULL DEFAULT 'USD',
    password_hash VARCHAR(255) NOT NULL,
    user_type     VARCHAR(20)  NOT NULL DEFAULT 'DEMO_USER'
    CHECK (user_type IN ('VIEW_ONLY', 'DEMO_USER', 'PREMIUM_USER')),
    created_at    TIMESTAMP    NOT NULL DEFAULT NOW()
    );