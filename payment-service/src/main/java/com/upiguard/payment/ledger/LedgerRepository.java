package com.upiguard.payment.ledger;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface LedgerRepository extends JpaRepository<LedgerEntry, Long> {

    List<LedgerEntry> findByJournalId(UUID journalId);

    List<LedgerEntry> findByTransactionId(UUID transactionId);

    /** Wallets whose cached balance differs from the sum of their ledger entries. */
    @Query(value = """
            select w.id as walletId, w.balance_paise as cachedPaise, coalesce(sum(e.amount_paise), 0) as ledgerPaise
            from wallets w left join ledger_entries e on e.wallet_id = w.id
            group by w.id, w.balance_paise
            having w.balance_paise <> coalesce(sum(e.amount_paise), 0)
            order by w.id
            """, nativeQuery = true)
    List<WalletMismatch> findWalletMismatches();

    /** Journals whose entries don't sum to zero, i.e. money created or destroyed. */
    @Query(value = """
            select cast(journal_id as varchar) as journalId, sum(amount_paise) as totalPaise
            from ledger_entries group by journal_id having sum(amount_paise) <> 0
            """, nativeQuery = true)
    List<UnbalancedJournal> findUnbalancedJournals();

    @Query(value = "select count(*) from wallets", nativeQuery = true)
    long countWallets();

    @Query(value = "select count(distinct journal_id) from ledger_entries", nativeQuery = true)
    long countJournals();

    interface WalletMismatch {
        Long getWalletId();
        Long getCachedPaise();
        Long getLedgerPaise();
    }

    interface UnbalancedJournal {
        String getJournalId();
        Long getTotalPaise();
    }
}
