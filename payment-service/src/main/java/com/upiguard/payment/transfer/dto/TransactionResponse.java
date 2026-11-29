package com.upiguard.payment.transfer.dto;

import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(
        UUID id,
        String direction,
        String counterpartyUpiId,
        String amount,
        String status,
        String note,
        Instant createdAt) {
}
