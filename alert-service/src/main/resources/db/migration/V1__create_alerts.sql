CREATE TABLE IF NOT EXISTS alerts (
    id                     UUID             PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                VARCHAR(255)     NOT NULL,
    category               VARCHAR(50)      NOT NULL,
    alert_type             VARCHAR(50)      NOT NULL,
    notification_types     VARCHAR(255)     NOT NULL,
    month                  VARCHAR(7)       NOT NULL,
    limit_amount           NUMERIC(10, 2)   NOT NULL,
    spent_amount           NUMERIC(10, 2)   NOT NULL,
    percentage             DOUBLE PRECISION NOT NULL,
    superseded             BOOLEAN          NOT NULL DEFAULT FALSE,
    sns_message_id         VARCHAR(255),
    sent_at                TIMESTAMP        NOT NULL DEFAULT NOW()
    );

CREATE TABLE IF NOT EXISTS alert_preferences (
    user_id              VARCHAR(255)  PRIMARY KEY,
    notification_types   VARCHAR(255)  NOT NULL DEFAULT 'EMAIL',
    warning_alerts       BOOLEAN       NOT NULL DEFAULT TRUE,
    exceeded_alerts      BOOLEAN       NOT NULL DEFAULT TRUE,
    updated_at           TIMESTAMP     NOT NULL DEFAULT NOW()
    );

CREATE INDEX IF NOT EXISTS idx_alerts_user_id    ON alerts (user_id);
CREATE INDEX IF NOT EXISTS idx_alerts_user_month ON alerts (user_id, month);