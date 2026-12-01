package com.upiguard.payment.ledger;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One line of a journal. Immutable: no setters, and PostgreSQL rejects UPDATE/DELETE on the table. */
@Entity
@Table(name = "ledger_entries")
public class LedgerEntry {

    public enum Kind { TRANSFER, TOP_UP, OPENING_BALANCE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "journal_id", nullable = false)
    private UUID journalId;

    @Column(name = "wallet_id")
    private Long walletId;

    @Column(name = "external_account", length = 40)
    private String externalAccount;

    /** Signed from the account's point of view: + money in, - money out. */
    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Kind kind;

    @Column(name = "transaction_id")
    private UUID transactionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    private LedgerEntry(UUID journalId, Long walletId, String externalAccount, long amountPaise, Kind kind,
                        UUID transactionId, Instant createdAt) {
        this.journalId = journalId;
        this.walletId = walletId;
        this.externalAccount = externalAccount;
        this.amountPaise = amountPaise;
        this.kind = kind;
        this.transactionId = transactionId;
        this.createdAt = createdAt;
    }

    static LedgerEntry forWallet(UUID journal, Long walletId, long amountPaise, Kind kind, UUID txId, Instant at) {
        return new LedgerEntry(journal, walletId, null, amountPaise, kind, txId, at);
    }

    static LedgerEntry forExternal(UUID journal, String account, long amountPaise, Kind kind, Instant at) {
        return new LedgerEntry(journal, null, account, amountPaise, kind, null, at);
    }

    public Long getId() { return id; }
    public UUID getJournalId() { return journalId; }
    public Long getWalletId() { return walletId; }
    public String getExternalAccount() { return externalAccount; }
    public long getAmountPaise() { return amountPaise; }
    public Kind getKind() { return kind; }
    public UUID getTransactionId() { return transactionId; }
    public Instant getCreatedAt() { return createdAt; }
}
