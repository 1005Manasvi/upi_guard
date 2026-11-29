-- One row per thing a human should look at: a flagged payment, or a suspected mule ring.
CREATE TABLE review_cases (
    id               BIGSERIAL PRIMARY KEY,
    kind             VARCHAR(20)      NOT NULL,           -- TRANSACTION | RING
    status           VARCHAR(20)      NOT NULL,           -- OPEN | CONFIRMED_FRAUD | CLEARED
    priority         DOUBLE PRECISION NOT NULL,           -- 0..1, higher is reviewed first
    transaction_id   UUID UNIQUE REFERENCES transactions (id),
    ring_fingerprint VARCHAR(64) UNIQUE,                  -- same ring found again -> same case
    ring_details     VARCHAR(20000),                      -- JSON from the fraud service
    report           VARCHAR(20000),
    report_source    VARCHAR(60),                         -- model name, or "template"
    created_at       TIMESTAMPTZ      NOT NULL,
    resolved_at      TIMESTAMPTZ,
    resolved_by      BIGINT REFERENCES users (id),
    resolution_note  VARCHAR(500),
    CONSTRAINT ck_case_kind CHECK (
        (kind = 'TRANSACTION' AND transaction_id IS NOT NULL AND ring_fingerprint IS NULL) OR
        (kind = 'RING' AND ring_fingerprint IS NOT NULL AND transaction_id IS NULL))
);

-- The queue view: open cases, most urgent first.
CREATE INDEX idx_cases_status_priority ON review_cases (status, priority DESC, created_at);

-- The ring scan reads the last few days of successful payments.
CREATE INDEX idx_tx_status_created ON transactions (status, created_at);
