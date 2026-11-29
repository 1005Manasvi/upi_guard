package com.upiguard.payment;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.fraud.FraudClient;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudResult;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private Long newUser(String name) {
        String email = name + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.com";
        authService.register(new RegisterRequest(name, email, "password123"));
        return users.findByEmail(email).orElseThrow().getId();
    }

    private TransferRequest pay(Long receiverUserId, String amount) {
        return new TransferRequest(walletService.getMyWallet(receiverUserId).upiId(), new BigDecimal(amount), null);
    }
}
