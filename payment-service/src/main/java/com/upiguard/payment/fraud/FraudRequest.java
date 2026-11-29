package com.upiguard.payment.fraud;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;

/**
 * Raw facts about a payment, sent to the fraud service. Feature engineering happens in Python,
 * so training and live scoring share one implementation.
 * Names ending in digits need @JsonProperty: Jackson's snake_case does not split "30d" from "count".
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record FraudRequest(
        long amountPaise,
        Instant createdAt,
        long senderBalancePaise,
        Instant senderAccountCreatedAt,
        @JsonProperty("sender_tx_count_30d") long senderTxCount30d,
        @JsonProperty("sender_avg_amount_paise_30d") double senderAvgAmountPaise30d,
        @JsonProperty("sender_tx_count_1h") long senderTxCount1h,
        Instant receiverAccountCreatedAt,
        boolean paidReceiverBefore,
        @JsonProperty("receiver_distinct_senders_24h") long receiverDistinctSenders24h) {
}
