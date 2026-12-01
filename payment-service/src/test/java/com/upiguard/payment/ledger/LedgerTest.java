package com.upiguard.payment.ledger;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.fraud.FraudClient;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudResult;
import com.upiguard.payment.ledger.LedgerEntry.Kind;
import com.upiguard.payment.transfer.TransferService;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest
class LedgerTest {

    @MockitoBean FraudClient fraudClient;

    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired UserRepository users;
    @Autowired WalletRepository wallets;
    @Autowired LedgerRepository entries;
    @Autowired Reconciliation reconciliation;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void allowByDefault() {
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test"));
    }

    @Test
    void aTopUpIsFundedByTheExternalBankAccount() {
        Long asha = newUser("asha");
        walletService.topUp(asha, new BigDecimal("500.00"));

        List<LedgerEntry> journal = entriesOfWallet(asha);
        assertThat(journal).hasSize(1);
        List<LedgerEntry> both = entries.findByJournalId(journal.getFirst().getJournalId());
        assertThat(both).extracting(LedgerEntry::getAmountPaise).containsExactlyInAnyOrder(50_000L, -50_000L);
        assertThat(both).extracting(LedgerEntry::getExternalAccount).contains(Ledger.TOP_UP_SOURCE);
        assertThat(both).allMatch(e -> e.getKind() == Kind.TOP_UP);
    }

    @Test
    void aTransferIsOneBalancedJournalLinkedToThePayment() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));

        UUID txId = transferService.transfer(asha, pay(bala, "250.50"), "key-ledger-01").transaction().id();

        List<LedgerEntry> lines = entries.findByTransactionId(txId);
        assertThat(lines).hasSize(2);
        assertThat(lines).extracting(LedgerEntry::getJournalId).containsOnly(lines.getFirst().getJournalId());
        assertThat(lines.stream().mapToLong(LedgerEntry::getAmountPaise).sum()).isZero();
        assertThat(lines).filteredOn(e -> e.getWalletId().equals(walletOf(asha)))
                .singleElement().extracting(LedgerEntry::getAmountPaise).isEqualTo(-25_050L);
        assertThat(lines).filteredOn(e -> e.getWalletId().equals(walletOf(bala)))
                .singleElement().extracting(LedgerEntry::getAmountPaise).isEqualTo(25_050L);
    }

    @Test
    void blockedAndFailedPaymentsWriteNothing() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("100.00"));

        when(fraudClient.score(any())).thenReturn(new FraudResult(0.99, FraudDecision.BLOCK, List.of(), "test"));
        UUID blocked = transferService.transfer(asha, pay(bala, "90.00"), "key-ledger-02").transaction().id();
        assertThat(entries.findByTransactionId(blocked)).isEmpty();

        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test"));
        assertThrows(ApiException.class, () -> transferService.transfer(asha, pay(bala, "500.00"), "key-ledger-03"));

        // Only the top-up touched Asha's wallet; nothing reached Bala's.
        assertThat(entriesOfWallet(asha)).hasSize(1);
        assertThat(entriesOfWallet(bala)).isEmpty();
    }

    @Test
    void reconciliationPassesWhenEveryMovementWentThroughTheLedger() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("300.00"));
        transferService.transfer(asha, pay(bala, "120.00"), "key-ledger-04");
        transferService.transfer(bala, pay(asha, "20.00"), "key-ledger-05");

        Reconciliation.Report report = reconciliation.run();
        assertThat(report.ok()).as("mismatches %s, unbalanced %s",
                report.walletMismatches(), report.unbalancedJournals()).isTrue();
        assertThat(report.walletsChecked()).isPositive();
    }

    @Test
    @Transactional // rolled back afterwards, so the tampering doesn't leak into other tests
    void reconciliationCatchesABalanceChangedBehindTheLedgersBack() {
        Long asha = newUser("asha");
        walletService.topUp(asha, new BigDecimal("100.00"));
        wallets.flush(); // write the top-up's balance first, so Hibernate can't overwrite the tampering below
        // Someone edits a balance directly in the database: ₹999 appears from nowhere.
        jdbc.update("update wallets set balance_paise = balance_paise + 99900 where id = ?", walletOf(asha));

        Reconciliation.Report report = reconciliation.run();
        assertThat(report.ok()).isFalse();
        assertThat(report.walletMismatches()).singleElement().satisfies(m -> {
            assertThat(m.walletId()).isEqualTo(walletOf(asha));
            assertThat(m.cachedPaise()).isEqualTo(10_000L + 99_900L);
            assertThat(m.ledgerPaise()).isEqualTo(10_000L);
        });
    }

    private List<LedgerEntry> entriesOfWallet(Long userId) {
        Long walletId = walletOf(userId);
        return entries.findAll().stream().filter(e -> walletId.equals(e.getWalletId())).toList();
    }

    private Long walletOf(Long userId) {
        return wallets.findIdByUserId(userId).orElseThrow();
    }

    private Long newUser(String name) {
        String email = name + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.com";
        authService.register(new RegisterRequest(name, email, "password123"));
        return users.findByEmail(email).orElseThrow().getId();
    }

    private TransferRequest pay(Long receiverUserId, String amount) {
        return new TransferRequest(walletService.getMyWallet(receiverUserId).upiId(), new BigDecimal(amount), null);
    }
}
