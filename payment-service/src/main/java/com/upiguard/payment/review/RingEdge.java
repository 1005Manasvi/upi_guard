package com.upiguard.payment.review;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

/** One successful payment as an edge of the transaction graph. Wallet IDs only, no personal details. */
public record RingEdge(@JsonProperty("tx_id") UUID txId,
                       @JsonProperty("sender") Long senderWalletId,
                       @JsonProperty("receiver") Long receiverWalletId,
                       @JsonProperty("amount_paise") long amountPaise,
                       @JsonProperty("created_at") Instant createdAt) {
}
