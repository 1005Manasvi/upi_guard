package com.upiguard.payment;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.fraud.FraudClient;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudResult;
import com.upiguard.payment.ledger.Reconciliation;
import com.upiguard.payment.review.RingEdge;
import com.upiguard.payment.transfer.TransactionRepository;
import com.upiguard.payment.transfer.TransferService;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * The other tests use H2 with Hibernate creating the tables, so they never run the real Flyway migrations.
 * This one starts a throwaway PostgreSQL 16 in Docker, applies every migration, lets Hibernate validate the
 * entities against the result, and makes a payment. Skipped when Docker is not available.
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"})
@Testcontainers(disabledWithoutDocker = true)
class PostgresMigrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @MockitoBean FraudClient fraudClient;

    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired TransactionRepository transactions;
    @Autowired UserRepository users;
    @Autowired Reconciliation reconciliation;

    @Test
    void migrationsMatchTheEntitiesAndAFlaggedPaymentOpensACase() {
        // Context startup already proved Hibernate's validation passed against the migrated schema.
        Integer applied = jdbc.queryForObject("select count(*) from flyway_schema_history where success", Integer.class);
        Integer latest = jdbc.queryForObject("select max(installed_rank) from flyway_schema_history", Integer.class);
        assertEquals(latest, applied);

        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("500.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.7, FraudDecision.REVIEW, List.of(), "test-model"));

        UUID txId = transferService.transfer(asha, pay(bala, "120.25"), "key-pg-000001").transaction().id();

        assertEquals("379.75", walletService.getMyWallet(asha).balance());
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from review_cases where transaction_id = ? and status = 'OPEN'", Integer.class, txId));
        List<RingEdge> edges = transactions.findGraphEdgesSince(Instant.now().minus(1, ChronoUnit.HOURS));
        assertEquals(12_025, edges.stream().filter(e -> e.txId().equals(txId)).findFirst().orElseThrow().amountPaise());
    }

    @Test
    void ledgerEntriesCannotBeEditedOrDeleted() {
        Long asha = newUser("asha");
        walletService.topUp(asha, new BigDecimal("10.00"));
        Long walletId = jdbc.queryForObject("select id from wallets where user_id = ?", Long.class, asha);

        var update = assertThrows(DataAccessException.class, () -> jdbc.update(
                "update ledger_entries set amount_paise = 999999 where wallet_id = ?", walletId));
        assertTrue(update.getMostSpecificCause().getMessage().contains("append-only"));
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "delete from ledger_entries where wallet_id = ?", walletId));
    }

    /**
     * Real row locks under contention: 8 threads send 400 payments in every direction between 5 wallets.
     * Lowest-ID-first locking must prevent deadlocks, and afterwards no money may have been created or lost.
     */
    @Test
    void concurrentTransfersNeitherDeadlockNorLoseMoney() throws Exception {
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test-model"));
        List<Long> people = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Long u = newUser("c" + i);
            walletService.topUp(u, new BigDecimal("1000.00"));
            people.add(u);
        }
        List<String> upi = people.stream().map(u -> walletService.getMyWallet(u).upiId()).toList();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> jobs = new ArrayList<>();
        for (int n = 0; n < 400; n++) {
            int from = n % 5, to = (n * 3 + 1 + n / 5) % 5;
            if (from == to) to = (to + 1) % 5;
            int target = to, amount = 1 + (n * 37) % 300;
            jobs.add(pool.submit(() -> {
                try {
                    transferService.transfer(people.get(from),
                            new TransferRequest(upi.get(target), new BigDecimal(amount), null), UUID.randomUUID().toString());
                    ok.incrementAndGet();
                } catch (ApiException e) {
                    if (e.getMessage().equals("Insufficient balance")) insufficient.incrementAndGet();
                    else unexpected.add(e);
                } catch (Throwable t) {
                    unexpected.add(t); // a deadlock would surface here
                }
            }));
        }
        for (Future<?> job : jobs) job.get(60, TimeUnit.SECONDS);
        pool.shutdown();

        assertTrue(unexpected.isEmpty(), "unexpected failures: " + unexpected);
        assertEquals(400, ok.get() + insufficient.get());
        long total = people.stream()
                .mapToLong(u -> new BigDecimal(walletService.getMyWallet(u).balance()).movePointRight(2).longValueExact())
                .sum();
        assertEquals(5 * 100_000L, total, "money was created or destroyed");

        Reconciliation.Report report = reconciliation.run();
        assertTrue(report.ok(), "mismatches " + report.walletMismatches() + ", unbalanced " + report.unbalancedJournals());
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
