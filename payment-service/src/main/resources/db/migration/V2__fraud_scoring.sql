ALTER TABLE transactions
    ADD COLUMN fraud_score         DOUBLE PRECISION,
    ADD COLUMN fraud_decision      VARCHAR(20),
    ADD COLUMN fraud_reasons       VARCHAR(2000),
    ADD COLUMN fraud_model_version VARCHAR(40);

-- "Has the sender paid this receiver before?" is asked on every transfer.
CREATE INDEX idx_tx_sender_receiver ON transactions (sender_wallet_id, receiver_wallet_id);
