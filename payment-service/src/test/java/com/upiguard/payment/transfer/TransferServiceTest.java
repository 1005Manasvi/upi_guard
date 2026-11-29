package com.upiguard.payment.transfer;

import com.upiguard.payment.auth.AuthService;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.transfer.dto.TransferResult;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class TransferServiceTest {

    @Autowired AuthService authService;
    @Autowired WalletService walletService;
    @Autowired TransferService transferService;
    @Autowired UserRepository users;

    @Test
    void transferMovesMoneyBetweenWallets() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));

        transferService.transfer(asha, pay(bala, "250.50"), "key-move-0001");

        assertEquals("749.50", balance(asha));
        assertEquals("250.50", balance(bala));
    }

    @Test
    void insufficientBalanceIsRejectedAndNothingChanges() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("100.00"));

        ApiException ex = assertThrows(ApiException.class,
                () -> transferService.transfer(asha, pay(bala, "500.00"), "key-poor-0001"));

        assertEquals("Insufficient balance", ex.getMessage());
        assertEquals("100.00", balance(asha));
        assertEquals("0.00", balance(bala));
    }

    @Test
    void retryWithSameIdempotencyKeyChargesOnlyOnce() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));

        TransferResult first = transferService.transfer(asha, pay(bala, "300.00"), "key-retry-0001");
        TransferResult retry = transferService.transfer(asha, pay(bala, "300.00"), "key-retry-0001");

        assertFalse(first.replayed());
        assertTrue(retry.replayed());
        assertEquals(first.transaction().id(), retry.transaction().id());
        assertEquals("700.00", balance(asha));
    }

    @Test
    void reusingKeyForADifferentPaymentIsRejected() {
        Long asha = newUser("asha");
        Long bala = newUser("bala");
        walletService.topUp(asha, new BigDecimal("1000.00"));
        transferService.transfer(asha, pay(bala, "100.00"), "key-reuse-0001");

        assertThrows(ApiException.class,
                () -> transferService.transfer(asha, pay(bala, "900.00"), "key-reuse-0001"));
        assertEquals("900.00", balance(asha));
    }

    @Test
    void cannotPayYourself() {
        Long asha = newUser("asha");
        walletService.topUp(asha, new BigDecimal("100.00"));

        assertThrows(ApiException.class,
                () -> transferService.transfer(asha, pay(asha, "10.00"), "key-self-0001"));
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
