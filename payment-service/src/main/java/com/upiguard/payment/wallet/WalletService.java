package com.upiguard.payment.wallet;

import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.common.Money;
import com.upiguard.payment.ledger.Ledger;
import com.upiguard.payment.wallet.dto.WalletResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
public class WalletService {

    private final WalletRepository wallets;
    private final Ledger ledger;

    public WalletService(WalletRepository wallets, Ledger ledger) {
        this.wallets = wallets;
        this.ledger = ledger;
    }

    @Transactional(readOnly = true)
    public WalletResponse getMyWallet(Long userId) {
        Wallet wallet = wallets.findByUserId(userId)
                .orElseThrow(() -> ApiException.notFound("Wallet not found"));
        return WalletResponse.from(wallet);
    }

    /** Simulates loading money from a linked bank account. */
    @Transactional
    public WalletResponse topUp(Long userId, BigDecimal amount) {
        long paise = Money.toPaise(amount);
        Long walletId = wallets.findIdByUserId(userId)
                .orElseThrow(() -> ApiException.notFound("Wallet not found"));
        Wallet wallet = wallets.findByIdForUpdate(walletId).orElseThrow();
        wallet.credit(paise);
        ledger.postTopUp(walletId, paise);
        return WalletResponse.from(wallet);
    }
}
