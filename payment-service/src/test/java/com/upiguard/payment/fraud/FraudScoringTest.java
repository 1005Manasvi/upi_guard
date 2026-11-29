package com.upiguard.payment.fraud;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.transfer.PaymentTransaction;
import com.upiguard.payment.transfer.TransactionRepository;
import com.upiguard.payment.transfer.TransferService;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.transfer.dto.TransferResult;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
class FraudScoringTest {

    @MockitoBean FraudClient fraudClient;

    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired TransactionRepository transactions;
    @Autowired UserRepository users;

    @Test
    void blockedPaymentMovesNoMoneyButIsRecordedWithReasons() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.97, FraudDecision.BLOCK,
                List.of(new FraudResult.Reason("receiver_account_age_days", 0.5, 2.1, "Receiver account is 0.5 days old")),
                "test-model"));

        TransferResult result = transferService.transfer(asha, pay(bala, "900.00"), "key-block-0001");

        assertEquals("BLOCKED", result.transaction().status());
        assertEquals("1000.00", balance(asha));
        assertEquals("0.00", balance(bala));
        PaymentTransaction saved = transactions.findById(result.transaction().id()).orElseThrow();
        assertEquals(FraudDecision.BLOCK, saved.getFraudDecision());
        assertEquals("test-model", saved.getFraudModelVersion());
        assertTrue(saved.getFraudReasons().contains("receiver_account_age_days"));

        // The receiver never sees a payment that was blocked.
        assertTrue(transferService.history(bala, 0, 20).isEmpty());

        // A retry returns the same blocked result without asking the model again.
        TransferResult retry = transferService.transfer(asha, pay(bala, "900.00"), "key-block-0001");
        assertTrue(retry.replayed());
        assertEquals("BLOCKED", retry.transaction().status());
        verify(fraudClient, times(1)).score(any());
    }

    @Test
    void reviewedPaymentGoesThroughAndIsFlagged() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.6, FraudDecision.REVIEW, List.of(), "test-model"));

        TransferResult result = transferService.transfer(asha, pay(bala, "100.00"), "key-review-01");

        assertEquals("SUCCESS", result.transaction().status());
        assertEquals("900.00", balance(asha));
        assertEquals(FraudDecision.REVIEW,
                transactions.findById(result.transaction().id()).orElseThrow().getFraudDecision());
    }

    @Test
    void fraudServiceReceivesTheSendersRecentActivity() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        when(fraudClient.score(any())).thenReturn(new FraudResult(0.01, FraudDecision.ALLOW, List.of(), "test-model"));

        transferService.transfer(asha, pay(bala, "200.00"), "key-ctx-00001");
        transferService.transfer(asha, pay(bala, "50.00"), "key-ctx-00002");

        ArgumentCaptor<FraudRequest> sent = ArgumentCaptor.forClass(FraudRequest.class);
        verify(fraudClient, times(2)).score(sent.capture());
        FraudRequest second = sent.getAllValues().get(1);
        assertEquals(5_000, second.amountPaise());
        assertEquals(80_000, second.senderBalancePaise());
        assertEquals(1, second.senderTxCount30d());
        assertEquals(20_000.0, second.senderAvgAmountPaise30d());
        assertEquals(1, second.senderTxCount1h());
        assertTrue(second.paidReceiverBefore());
        assertEquals(1, second.receiverDistinctSenders24h());
        assertFalse(sent.getAllValues().get(0).paidReceiverBefore());
    }

    @Test
    void unreachableFraudServiceFailsOpenAsUnscored() {
        FraudClient real = new FraudClient(RestClient.builder(), "http://127.0.0.1:1", 200);

        FraudResult result = real.score(new FraudRequest(100, null, 0, null, 0, 0, 0, null, false, 0));

        assertEquals(FraudDecision.UNSCORED, result.decision());
    }

    private Long newUser(String name) {
        String email = name + "-" + UUID.randomUUID().toString().substring(0, 8) + "@test.com";
        authService.register(new RegisterRequest(name, email, "password123"));
        return users.findByEmail(email).orElseThrow().getId();
    }

    private TransferRequest pay(Long receiverUserId, String amount) {
        return new TransferRequest(walletService.getMyWallet(receiverUserId).upiId(), new BigDecimal(amount), null);
    }

    private String balance(Long userId) {
        return walletService.getMyWallet(userId).balance();
    }
}
