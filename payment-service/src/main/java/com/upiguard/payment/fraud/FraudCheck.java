package com.upiguard.payment.fraud;

import com.upiguard.payment.transfer.TransactionRepository;
import com.upiguard.payment.wallet.WalletRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Gathers recent activity of both parties from the database and asks the fraud service for a score. */
@Component
public class FraudCheck {

    private final FraudClient client;
    private final WalletRepository wallets;
    private final TransactionRepository transactions;

    public FraudCheck(FraudClient client, WalletRepository wallets, TransactionRepository transactions) {
        this.client = client;
        this.wallets = wallets;
        this.transactions = transactions;
    }

    /** What was asked (the features) and what the fraud service answered. */
    public record Assessment(FraudRequest features, FraudResult result) {
    }

    public Assessment assess(Long senderId, Long receiverId, long amountPaise) {
        Instant now = Instant.now();
        Instant monthAgo = now.minus(30, ChronoUnit.DAYS);
        Double avg = transactions.averageSentSince(senderId, monthAgo);

        FraudRequest features = new FraudRequest(
                amountPaise,
                now,
                wallets.findBalancePaise(senderId),
                wallets.findOwnerCreatedAt(senderId),
                transactions.countSentSince(senderId, monthAgo),
                avg == null ? 0 : avg,
                transactions.countBySenderWalletIdAndCreatedAtAfter(senderId, now.minus(1, ChronoUnit.HOURS)),
                wallets.findOwnerCreatedAt(receiverId),
                transactions.hasPaidBefore(senderId, receiverId),
                transactions.countDistinctSendersSince(receiverId, now.minus(24, ChronoUnit.HOURS)));
        return new Assessment(features, client.score(features));
    }
}
