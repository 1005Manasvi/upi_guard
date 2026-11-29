package com.upiguard.payment.transfer.dto;

public record TransferResult(TransactionResponse transaction, boolean replayed) {
}
