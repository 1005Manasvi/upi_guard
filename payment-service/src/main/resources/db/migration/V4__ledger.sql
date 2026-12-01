-- Double-entry ledger: every money movement is a journal of entries that sum to zero.
-- Entries belong either to a wallet or to an external account (e.g. the bank that funds top-ups).
-- Amounts are signed from the account's point of view: + money in, - money out.
-- wallets.balance_paise stays as a cached projection for fast reads and row locks; the ledger is the
-- source of truth, and reconciliation checks the two agree.
CREATE TABLE ledger_entries (
    id               BIGSERIAL PRIMARY KEY,
    journal_id       UUID        NOT NULL,
    wallet_id        BIGINT      REFERENCES wallets (id),
    external_account VARCHAR(40),
    amount_paise     BIGINT      NOT NULL CHECK (amount_paise <> 0),
    kind             VARCHAR(20) NOT NULL,
    transaction_id   UUID        REFERENCES transactions (id),
    created_at       TIMESTAMPTZ NOT NULL,
    CONSTRAINT ledger_entry_has_one_account CHECK ((wallet_id IS NULL) <> (external_account IS NULL))
);

CREATE INDEX idx_ledger_wallet  ON ledger_entries (wallet_id, id);
CREATE INDEX idx_ledger_journal ON ledger_entries (journal_id);

-- Append-only: history is corrected with a new reversing journal, never edited.
CREATE FUNCTION ledger_entries_are_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only: post a reversing journal instead of %', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_no_update_or_delete
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_are_append_only();

-- Wallets that already hold money get an opening-balance journal, so the books balance from day one:
-- + to the wallet, - to the external "opening_balances" account.
CREATE TEMPORARY TABLE opening ON COMMIT DROP AS
    SELECT id AS wallet_id, balance_paise, gen_random_uuid() AS journal_id
    FROM wallets WHERE balance_paise > 0;

INSERT INTO ledger_entries (journal_id, wallet_id, external_account, amount_paise, kind, created_at)
SELECT journal_id, wallet_id, NULL, balance_paise, 'OPENING_BALANCE', now() FROM opening
UNION ALL
SELECT journal_id, NULL, 'opening_balances', -balance_paise, 'OPENING_BALANCE', now() FROM opening;
