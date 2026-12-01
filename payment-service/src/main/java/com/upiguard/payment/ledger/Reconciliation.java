package com.upiguard.payment.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Proves the books are consistent: every wallet's cached balance equals the sum of its ledger entries, and
 * every journal sums to zero (no money created or destroyed). Runs nightly and on demand from the admin API.
 */
@Service
public class Reconciliation {

    private static final Logger log = LoggerFactory.getLogger(Reconciliation.class);

    private final LedgerRepository ledger;

    public Reconciliation(LedgerRepository ledger) {
        this.ledger = ledger;
    }

    public record Report(Instant checkedAt, long walletsChecked, long journalsChecked,
                         List<WalletMismatch> walletMismatches, List<UnbalancedJournal> unbalancedJournals) {
        public boolean ok() {
            return walletMismatches.isEmpty() && unbalancedJournals.isEmpty();
        }
    }

    public record WalletMismatch(long walletId, long cachedPaise, long ledgerPaise) {
    }

    public record UnbalancedJournal(String journalId, long totalPaise) {
    }

    /** REPEATABLE READ: all queries see one snapshot, so payments committing meanwhile can't cause false alarms. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report run() {
        List<WalletMismatch> wallets = ledger.findWalletMismatches().stream()
                .map(m -> new WalletMismatch(m.getWalletId(), m.getCachedPaise(), m.getLedgerPaise())).toList();
        List<UnbalancedJournal> journals = ledger.findUnbalancedJournals().stream()
                .map(j -> new UnbalancedJournal(j.getJournalId(), j.getTotalPaise())).toList();
        return new Report(Instant.now(), ledger.countWallets(), ledger.countJournals(), wallets, journals);
    }

    @Scheduled(cron = "${app.ledger.reconcile-cron:0 30 2 * * *}", zone = "Asia/Kolkata")
    void nightly() {
        Report r = run();
        if (r.ok()) {
            log.info("Ledger reconciliation OK: {} wallets, {} journals", r.walletsChecked(), r.journalsChecked());
        } else {
            // In production this would page someone.
            log.error("LEDGER RECONCILIATION FAILED: {} wallet mismatches, {} unbalanced journals: {} {}",
                    r.walletMismatches().size(), r.unbalancedJournals().size(),
                    r.walletMismatches(), r.unbalancedJournals());
        }
    }
}
