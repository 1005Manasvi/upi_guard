package com.upiguard.payment.review;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Request and response shapes of the admin review API. */
public final class CaseViews {

    private CaseViews() {
    }

    public record CaseSummary(Long id, String kind, String status, double priority, String headline,
                              boolean hasReport, Instant createdAt) {
    }

    public record TransactionView(UUID id, String fromUpiId, String toUpiId, String amount, String status,
                                  String note, Double fraudScore, String fraudDecision, JsonNode reasons,
                                  String modelVersion, Instant createdAt) {
    }

    /** Exactly one of transaction / ring is set, depending on kind. walletUpiIds names the ring's wallets. */
    public record CaseDetail(Long id, String kind, String status, double priority, String headline,
                             TransactionView transaction, JsonNode ring, Map<Long, String> walletUpiIds,
                             String report, String reportSource,
                             Instant createdAt, Instant resolvedAt, Long resolvedBy, String resolutionNote) {
    }

    public enum Outcome { CONFIRMED_FRAUD, CLEARED }

    public record ResolveRequest(@NotNull Outcome outcome, @Size(max = 500) String note) {
    }
}
