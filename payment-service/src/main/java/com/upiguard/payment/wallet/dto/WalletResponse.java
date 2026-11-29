package com.upiguard.payment.wallet.dto;

import com.upiguard.payment.common.Money;
import com.upiguard.payment.wallet.Wallet;

public record WalletResponse(String upiId, String balance) {

    public static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.getUpiId(), Money.format(wallet.getBalancePaise()));
    }
}
