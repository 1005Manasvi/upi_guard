package com.upiguard.payment;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Upgrades a database that already holds money (schema V3, before the ledger) to the latest version and
 * checks V4 gives every existing balance an opening journal, so the books balance from the first day.
 */
@Testcontainers(disabledWithoutDocker = true)
class LedgerMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void existingBalancesGetBalancedOpeningJournals() {
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        Flyway.configure().dataSource(ds).target("3").load().migrate();
        for (int i = 1; i <= 3; i++) {
            jdbc.update("insert into users (full_name, email, password_hash, role, created_at) "
                    + "values (?, ?, 'x', 'USER', now())", "User " + i, "u" + i + "@test.com");
        }
        jdbc.update("insert into wallets (user_id, upi_id, balance_paise) select id, 'u' || id || '@upiguard', "
                + "case email when 'u1@test.com' then 150000 when 'u2@test.com' then 2550 else 0 end from users");

        Flyway.configure().dataSource(ds).load().migrate();

        // One + entry per funded wallet (the empty one gets none), each matched by a - entry in the same journal.
        List<Map<String, Object>> perWallet = jdbc.queryForList("""
                select w.balance_paise as cached, coalesce(sum(e.amount_paise), 0) as ledger
                from wallets w left join ledger_entries e on e.wallet_id = w.id group by w.id, w.balance_paise""");
        perWallet.forEach(row -> assertEquals(((Number) row.get("cached")).longValue(),
                ((Number) row.get("ledger")).longValue()));
        assertEquals(2, jdbc.queryForObject("select count(distinct journal_id) from ledger_entries", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "select count(*) from (select journal_id from ledger_entries group by journal_id "
                        + "having sum(amount_paise) <> 0) j", Integer.class));
        assertEquals(-152_550L, jdbc.queryForObject("select sum(amount_paise) from ledger_entries "
                + "where external_account = 'opening_balances'", Long.class));
    }
}
