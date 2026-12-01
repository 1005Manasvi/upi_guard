package com.upiguard.payment.review;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.fraud.FraudClient;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudResult;
import com.upiguard.payment.review.CaseViews.Outcome;
import com.upiguard.payment.transfer.TransferService;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest
class TrainingLabelsTest {

    @MockitoBean FraudClient fraudClient;

    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired UserRepository users;
    @Autowired ReviewCaseRepository cases;
    @Autowired ReviewQueue queue;
    @Autowired TrainingLabels trainingLabels;

    @Test
    void resolvedCasesBecomeLabelledExamplesWithThePaymentTimeFeatures() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        Long admin = newUser("admin");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.7, FraudDecision.REVIEW, List.of(), "test"));

        UUID scam = transferService.transfer(asha, pay(bala, "600.00"), "key-label-001").transaction().id();
        UUID fine = transferService.transfer(asha, pay(bala, "50.00"), "key-label-002").transaction().id();
        UUID open = transferService.transfer(asha, pay(bala, "10.00"), "key-label-003").transaction().id();
        queue.resolve(caseOf(scam), admin, Outcome.CONFIRMED_FRAUD, "scam");
        queue.resolve(caseOf(fine), admin, Outcome.CLEARED, "known contact");

        TrainingLabels.Export export = trainingLabels.export();

        TrainingLabels.Label fraud = row(export, scam);
        assertThat(fraud.label()).isEqualTo(1);
        assertThat(fraud.source()).isEqualTo("case");
        assertThat(row(export, fine).label()).isZero();
        assertThat(export.rows()).noneMatch(r -> r.transactionId().equals(open)); // still open: no verdict yet

        // The same snake_case fields the Python TransactionContext expects, with the values at payment time.
        assertThat(fraud.features().path("amount_paise").asLong()).isEqualTo(60_000);
        assertThat(fraud.features().path("sender_balance_paise").asLong()).isEqualTo(100_000);
        assertThat(fraud.features().fieldNames()).toIterable().contains(
                "created_at", "sender_account_created_at", "sender_tx_count_30d", "sender_avg_amount_paise_30d",
                "sender_tx_count_1h", "receiver_account_created_at", "paid_receiver_before",
                "receiver_distinct_senders_24h");
        // The second payment saw the first one in the sender's history.
        assertThat(row(export, fine).features().path("paid_receiver_before").asBoolean()).isTrue();
    }

    private TrainingLabels.Label row(TrainingLabels.Export export, UUID tx) {
        return export.rows().stream().filter(r -> r.transactionId().equals(tx)).findFirst().orElseThrow();
    }

    private Long caseOf(UUID txId) {
        return cases.findAll().stream().filter(c -> txId.equals(c.getTransactionId())).findFirst().orElseThrow().getId();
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
