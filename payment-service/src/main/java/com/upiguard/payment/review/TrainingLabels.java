package com.upiguard.payment.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.upiguard.payment.transfer.PaymentTransaction;
import com.upiguard.payment.transfer.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Turns reviewers' decisions into labelled training data for the fraud model: the features each payment was
 * scored on (as they were at payment time) plus the human verdict, 1 = confirmed fraud, 0 = cleared.
 *
 * A payment case labels its own payment. A ring case labels every payment in the ring; if a payment also has
 * its own resolved case, that more specific decision wins. Features hold amounts, counts and account ages only,
 * no names or UPI IDs.
 */
@Service
public class TrainingLabels {

    public record Label(UUID transactionId, JsonNode features, int label, String source, Long caseId,
                        Instant resolvedAt) {
    }

    /** skippedNoFeatures: payments made before features were stored (migration V5), so they can't be used. */
    public record Export(Instant exportedAt, int labels, int fraud, int legit, int skippedNoFeatures,
                         List<Label> rows) {
    }

    private final ReviewCaseRepository cases;
    private final TransactionRepository transactions;
    private final ObjectMapper json;

    public TrainingLabels(ReviewCaseRepository cases, TransactionRepository transactions, ObjectMapper json) {
        this.cases = cases;
        this.transactions = transactions;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Export export() {
        List<ReviewCase> resolved = cases.findByStatusIn(List.of(ReviewCase.Status.CONFIRMED_FRAUD,
                ReviewCase.Status.CLEARED));

        // Ring verdicts first, then payment verdicts overwrite them: the more specific decision wins.
        Map<UUID, Pending> byTx = new LinkedHashMap<>();
        resolved.stream().filter(c -> c.getKind() == ReviewCase.Kind.RING)
                .forEach(c -> ringTxIds(c).forEach(tx -> byTx.put(tx, new Pending(c, "ring"))));
        resolved.stream().filter(c -> c.getKind() == ReviewCase.Kind.TRANSACTION)
                .forEach(c -> byTx.put(c.getTransactionId(), new Pending(c, "case")));

        Map<UUID, PaymentTransaction> txs = new LinkedHashMap<>();
        transactions.findAllById(byTx.keySet()).forEach(t -> txs.put(t.getId(), t));

        List<Label> rows = new ArrayList<>();
        int skipped = 0;
        for (var entry : byTx.entrySet()) {
            PaymentTransaction tx = txs.get(entry.getKey());
            JsonNode features = tx == null ? null : parse(tx.getFraudFeatures());
            if (features == null) {
                skipped++;
                continue;
            }
            ReviewCase c = entry.getValue().source();
            rows.add(new Label(tx.getId(), features, c.getStatus() == ReviewCase.Status.CONFIRMED_FRAUD ? 1 : 0,
                    entry.getValue().kind(), c.getId(), c.getResolvedAt()));
        }
        rows.sort(Comparator.comparing(Label::resolvedAt, Comparator.nullsFirst(Comparator.naturalOrder())));
        int fraud = (int) rows.stream().filter(r -> r.label() == 1).count();
        return new Export(Instant.now(), rows.size(), fraud, rows.size() - fraud, skipped, rows);
    }

    private record Pending(ReviewCase source, String kind) {
    }

    private List<UUID> ringTxIds(ReviewCase ring) {
        JsonNode ids = parse(ring.getRingDetails());
        if (ids == null || !ids.path("tx_ids").isArray()) return List.of();
        List<UUID> out = new ArrayList<>();
        ids.path("tx_ids").forEach(id -> {
            try {
                out.add(UUID.fromString(id.asText()));
            } catch (IllegalArgumentException ignored) {
                // not a payment id; skip it
            }
        });
        return out;
    }

    private JsonNode parse(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
