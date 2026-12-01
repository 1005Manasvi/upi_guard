package com.upiguard.payment.ledger;

import com.upiguard.payment.ledger.LedgerEntry.Kind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Posts balanced journals. Called inside the caller's transaction, after it has locked and updated the
 * wallets, so the cached balances and the ledger always commit (or roll back) together.
 */
@Service
public class Ledger {

    /** External account that funds demo top-ups (stands in for the user's bank). */
    public static final String TOP_UP_SOURCE = "bank_topups";

    private final LedgerRepository entries;

    public Ledger(LedgerRepository entries) {
        this.entries = entries;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postTransfer(UUID transactionId, Long senderWalletId, Long receiverWalletId, long amountPaise) {
        requirePositive(amountPaise);
        UUID journal = UUID.randomUUID();
        Instant now = Instant.now();
        post(List.of(
                LedgerEntry.forWallet(journal, senderWalletId, -amountPaise, Kind.TRANSFER, transactionId, now),
                LedgerEntry.forWallet(journal, receiverWalletId, amountPaise, Kind.TRANSFER, transactionId, now)));
        return journal;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postTopUp(Long walletId, long amountPaise) {
        requirePositive(amountPaise);
        UUID journal = UUID.randomUUID();
        Instant now = Instant.now();
        post(List.of(
                LedgerEntry.forExternal(journal, TOP_UP_SOURCE, -amountPaise, Kind.TOP_UP, now),
                LedgerEntry.forWallet(journal, walletId, amountPaise, Kind.TOP_UP, null, now)));
        return journal;
    }

    private void post(List<LedgerEntry> journal) {
        long sum = journal.stream().mapToLong(LedgerEntry::getAmountPaise).sum();
        if (sum != 0) {
            // A bug, never user input: refuse to write a journal that creates or destroys money.
            throw new IllegalStateException("Unbalanced journal: entries sum to " + sum + " paise");
        }
        entries.saveAll(journal);
    }

    private static void requirePositive(long amountPaise) {
        if (amountPaise <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
    }
}
