CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    full_name     VARCHAR(100) NOT NULL,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL
);

CREATE TABLE wallets (
    id            BIGSERIAL PRIMARY KEY,
    user_id       BIGINT       NOT NULL UNIQUE REFERENCES users (id),
    upi_id        VARCHAR(100) NOT NULL UNIQUE,
    balance_paise BIGINT       NOT NULL CHECK (balance_paise >= 0)
);

CREATE TABLE transactions (
    id                 UUID PRIMARY KEY,
    sender_wallet_id   BIGINT      NOT NULL REFERENCES wallets (id),
    receiver_wallet_id BIGINT      NOT NULL REFERENCES wallets (id),
    amount_paise       BIGINT      NOT NULL CHECK (amount_paise > 0),
    status             VARCHAR(20) NOT NULL,
    note               VARCHAR(140),
    idempotency_key    VARCHAR(64) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_sender_idempotency_key UNIQUE (sender_wallet_id, idempotency_key)
);

CREATE INDEX idx_tx_sender_created   ON transactions (sender_wallet_id, created_at DESC);
CREATE INDEX idx_tx_receiver_created ON transactions (receiver_wallet_id, created_at DESC);
