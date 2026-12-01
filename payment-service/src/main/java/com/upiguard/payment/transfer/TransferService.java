package com.upiguard.payment.transfer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.common.Money;
import com.upiguard.payment.fraud.FraudCheck;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.fraud.FraudRequest;
import com.upiguard.payment.fraud.FraudResult;
import com.upiguard.payment.ledger.Ledger;
import com.upiguard.payment.review.ReviewQueue;
import com.upiguard.payment.transfer.dto.TransactionResponse;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.transfer.dto.TransferResult;
import com.upiguard.payment.wallet.Wallet;
import com.upiguard.payment.wallet.WalletRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class TransferService {

    private final WalletRepository wallets;
    private final TransactionRepository transactions;
    private final FraudCheck fraudCheck;
    private final ObjectMapper json;
    private final ReviewQueue reviewQueue;
    private final Ledger ledger;

    public TransferService(WalletRepository wallets, TransactionRepository transactions,
                           FraudCheck fraudCheck, ObjectMapper json, ReviewQueue reviewQueue, Ledger ledger) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.fraudCheck = fraudCheck;
        this.json = json;
        this.reviewQueue = reviewQueue;
        this.ledger = ledger;
    }

    @Transactional
    public TransferResult transfer(Long senderUserId, TransferRequest request, String idempotencyKey) {
        Long senderId = wallets.findIdByUserId(senderUserId)
                .orElseThrow(() -> ApiException.notFound("Wallet not found"));
        long amountPaise = Money.toPaise(request.amount());
        String toUpiId = request.toUpiId().trim().toLowerCase(Locale.ROOT);

        Optional<PaymentTransaction> previous =
                transactions.findBySenderWalletIdAndIdempotencyKey(senderId, idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), senderId, amountPaise, toUpiId);
        }

        Long receiverId = wallets.findIdByUpiId(toUpiId)
                .orElseThrow(() -> ApiException.notFound("No account found for UPI ID " + toUpiId));
        if (receiverId.equals(senderId)) {
            throw ApiException.badRequest("You cannot send money to yourself");
        }

        // Score before taking row locks, so a slow fraud call never holds other payments up.
        FraudCheck.Assessment assessment = fraudCheck.assess(senderId, receiverId, amountPaise);
        FraudResult fraud = assessment.result();
        if (fraud.decision() == FraudDecision.BLOCK) {
            // Saved and returned, not thrown: an exception would roll back this record,
            // and the review queue needs to see blocked attempts.
            PaymentTransaction blocked = save(senderId, receiverId, amountPaise, TransactionStatus.BLOCKED,
                    request, idempotencyKey, assessment);
            return new TransferResult(toResponse(blocked, senderId, toUpiId), false);
        }

        // Always lock the lower wallet ID first, so concurrent A->B and B->A transfers cannot deadlock.
        Wallet first = lock(Math.min(senderId, receiverId));
        Wallet second = lock(Math.max(senderId, receiverId));
        Wallet sender = first.getId().equals(senderId) ? first : second;
        Wallet receiver = sender == first ? second : first;

        sender.debit(amountPaise);
        receiver.credit(amountPaise);

        // ALLOW, REVIEW and UNSCORED payments go through; REVIEW/UNSCORED ones are flagged for a human.
        PaymentTransaction tx = save(senderId, receiverId, amountPaise, TransactionStatus.SUCCESS,
                request, idempotencyKey, assessment);
        // Same DB transaction as the balance updates: the ledger and the cached balances commit together.
        // Blocked payments never reach here, so they move no money and write no entries.
        ledger.postTransfer(tx.getId(), senderId, receiverId, amountPaise);
        return new TransferResult(toResponse(tx, senderId, receiver.getUpiId()), false);
    }

    private PaymentTransaction save(Long senderId, Long receiverId, long amountPaise, TransactionStatus status,
                                    TransferRequest request, String idempotencyKey,
                                    FraudCheck.Assessment assessment) {
        FraudResult fraud = assessment.result();
        PaymentTransaction tx = new PaymentTransaction(senderId, receiverId, amountPaise, status,
                blankToNull(request.note()), idempotencyKey);
        tx.recordFraudCheck(fraud.score(), fraud.decision(), toJson(fraud.reasons()), fraud.modelVersion(),
                toJson(assessment.features()));
        PaymentTransaction saved = transactions.saveAndFlush(tx);
        reviewQueue.openIfFlagged(saved); // same DB transaction: payment and case commit together
        return saved;
    }

    private String toJson(FraudRequest features) {
        try {
            return json.writeValueAsString(features);
        } catch (JsonProcessingException e) {
            return null; // only used for retraining later, never worth failing a payment over
        }
    }

    private String toJson(List<FraudResult.Reason> reasons) {
        try {
            return reasons == null || reasons.isEmpty() ? null : json.writeValueAsString(reasons);
        } catch (JsonProcessingException e) {
            return null; // explanations are helpful, never worth failing a payment over
        }
    }

    @Transactional(readOnly = true)
    public List<TransactionResponse> history(Long userId, int page, int size) {
        Long walletId = wallets.findIdByUserId(userId)
                .orElseThrow(() -> ApiException.notFound("Wallet not found"));
        Page<PaymentTransaction> txs = transactions.findHistory(walletId, PageRequest.of(page, size));

        Set<Long> counterpartyIds = new HashSet<>();
        txs.forEach(t -> counterpartyIds.add(counterparty(t, walletId)));
        Map<Long, String> upiIds = wallets.findAllById(counterpartyIds).stream()
                .collect(Collectors.toMap(Wallet::getId, Wallet::getUpiId));

        return txs.map(t -> toResponse(t, walletId, upiIds.get(counterparty(t, walletId)))).getContent();
    }

    private TransferResult replay(PaymentTransaction tx, Long senderId, long amountPaise, String toUpiId) {
        String originalUpiId = wallets.findById(tx.getReceiverWalletId()).map(Wallet::getUpiId).orElse(null);
        if (tx.getAmountPaise() != amountPaise || !toUpiId.equals(originalUpiId)) {
            throw ApiException.unprocessable("This Idempotency-Key was already used for a different payment");
        }
        return new TransferResult(toResponse(tx, senderId, originalUpiId), true);
    }

    private Wallet lock(Long walletId) {
        return wallets.findByIdForUpdate(walletId)
                .orElseThrow(() -> ApiException.notFound("Wallet not found"));
    }

    private static Long counterparty(PaymentTransaction tx, Long walletId) {
        return tx.getSenderWalletId().equals(walletId) ? tx.getReceiverWalletId() : tx.getSenderWalletId();
    }

    private static TransactionResponse toResponse(PaymentTransaction tx, Long viewerWalletId, String counterpartyUpiId) {
        String direction = tx.getSenderWalletId().equals(viewerWalletId) ? "SENT" : "RECEIVED";
        return new TransactionResponse(tx.getId(), direction, counterpartyUpiId,
                Money.format(tx.getAmountPaise()), tx.getStatus().name(), tx.getNote(), tx.getCreatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
