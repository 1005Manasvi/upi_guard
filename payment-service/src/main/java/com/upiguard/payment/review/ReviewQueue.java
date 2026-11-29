package com.upiguard.payment.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.common.Money;
import com.upiguard.payment.fraud.FraudDecision;
import com.upiguard.payment.review.CaseViews.CaseDetail;
import com.upiguard.payment.review.CaseViews.CaseSummary;
import com.upiguard.payment.review.CaseViews.Outcome;
import com.upiguard.payment.review.CaseViews.TransactionView;
import com.upiguard.payment.transfer.PaymentTransaction;
import com.upiguard.payment.transfer.TransactionRepository;
import com.upiguard.payment.wallet.Wallet;
import com.upiguard.payment.wallet.WalletRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ReviewQueue {

    private static final Set<FraudDecision> FLAGGED =
            EnumSet.of(FraudDecision.REVIEW, FraudDecision.BLOCK, FraudDecision.UNSCORED);
    private static final int MAX_RING_JSON = 20_000;

    private final ReviewCaseRepository cases;
    private final TransactionRepository transactions;
    private final WalletRepository wallets;
    private final CaseIntelClient intel;
    private final ObjectMapper json;

    public ReviewQueue(ReviewCaseRepository cases, TransactionRepository transactions, WalletRepository wallets,
                       CaseIntelClient intel, ObjectMapper json) {
        this.cases = cases;
        this.transactions = transactions;
        this.wallets = wallets;
        this.intel = intel;
        this.json = json;
    }

    // ---- Opening cases ----

    /**
     * Called inside the transfer's database transaction, so a flagged payment and its case are committed
     * together: there is never a REVIEW payment without a case, or a case for a payment that rolled back.
     */
    public void openIfFlagged(PaymentTransaction tx) {
        if (tx.getFraudDecision() == null || !FLAGGED.contains(tx.getFraudDecision())) {
            return;
        }
        // UNSCORED has no score; 0.5 puts it in the middle of the queue.
        double priority = tx.getFraudScore() != null ? tx.getFraudScore() : 0.5;
        cases.save(ReviewCase.forTransaction(tx.getId(), priority));
    }

    /** Returns true if a new case was opened. A ring an admin already resolved is not reopened. */
    @Transactional
    public boolean openOrRefreshRing(JsonNode ring) {
        String fingerprint = ring.path("fingerprint").asText();
        double score = ring.path("score").asDouble();
        String details = fit((ObjectNode) ring.deepCopy());
        if (cases.refreshOpenRing(fingerprint, score, details) > 0 || cases.existsByRingFingerprint(fingerprint)) {
            return false;
        }
        cases.save(ReviewCase.forRing(fingerprint, score, details));
        return true;
    }

    /** Big rings list thousands of payment IDs; keep the first 100 so the JSON fits its column. */
    private static String fit(ObjectNode ring) {
        String s = ring.toString();
        if (s.length() <= MAX_RING_JSON) {
            return s;
        }
        ArrayNode ids = (ArrayNode) ring.path("tx_ids");
        ArrayNode kept = ring.putArray("tx_ids");
        for (int i = 0; i < Math.min(100, ids.size()); i++) {
            kept.add(ids.get(i));
        }
        ring.put("tx_ids_total", ids.size());
        return ring.toString();
    }

    // ---- Reading the queue ----

    @Transactional(readOnly = true)
    public List<CaseSummary> list(ReviewCase.Status status, int page, int size) {
        List<ReviewCase> page0 = cases.findByStatusOrderByPriorityDescCreatedAtAsc(status, PageRequest.of(page, size))
                .getContent();
        Set<UUID> txIds = page0.stream().map(ReviewCase::getTransactionId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, PaymentTransaction> txs = transactions.findAllById(txIds).stream()
                .collect(Collectors.toMap(PaymentTransaction::getId, Function.identity()));
        Set<Long> walletIds = new HashSet<>();
        txs.values().forEach(t -> {
            walletIds.add(t.getSenderWalletId());
            walletIds.add(t.getReceiverWalletId());
        });
        Map<Long, String> upi = upiIds(walletIds);

        return page0.stream().map(c -> new CaseSummary(c.getId(), c.getKind().name(), c.getStatus().name(),
                c.getPriority(), headline(c, txs.get(c.getTransactionId()), upi), c.getReport() != null,
                c.getCreatedAt())).toList();
    }

    @Transactional(readOnly = true)
    public CaseDetail detail(Long id) {
        ReviewCase c = find(id);
        TransactionView txView = null;
        JsonNode ring = null;
        Map<Long, String> upi;
        PaymentTransaction tx = null;

        if (c.getKind() == ReviewCase.Kind.TRANSACTION) {
            tx = transactions.findById(c.getTransactionId()).orElseThrow();
            upi = upiIds(Set.of(tx.getSenderWalletId(), tx.getReceiverWalletId()));
            txView = new TransactionView(tx.getId(), upi.get(tx.getSenderWalletId()), upi.get(tx.getReceiverWalletId()),
                    Money.format(tx.getAmountPaise()), tx.getStatus().name(), tx.getNote(), tx.getFraudScore(),
                    tx.getFraudDecision() == null ? null : tx.getFraudDecision().name(),
                    parse(tx.getFraudReasons()), tx.getFraudModelVersion(), tx.getCreatedAt());
        } else {
            ring = parse(c.getRingDetails());
            Set<Long> ids = new HashSet<>();
            ring.path("mules").forEach(m -> ids.add(m.path("wallet").asLong()));
            ring.path("collectors").forEach(w -> ids.add(w.asLong()));
            ring.path("victims").forEach(w -> ids.add(w.asLong()));
            upi = upiIds(ids);
        }
        return new CaseDetail(c.getId(), c.getKind().name(), c.getStatus().name(), c.getPriority(),
                headline(c, tx, upi), txView, ring, c.getKind() == ReviewCase.Kind.RING ? upi : null,
                c.getReport(), c.getReportSource(), c.getCreatedAt(), c.getResolvedAt(), c.getResolvedBy(),
                c.getResolutionNote());
    }

    // ---- Acting on a case ----

    /**
     * Not @Transactional on purpose: the LLM call can take many seconds, and holding a database
     * transaction (and connection) open that long would starve payments of connections.
     */
    public CaseDetail generateReport(Long id) {
        ReviewCase c = find(id);
        CaseIntelClient.ReportResult result = intel.writeReport(c.getKind(), factsFor(c));
        cases.saveReport(id, result.report(), result.generatedBy());
        return detail(id);
    }

    @Transactional
    public CaseDetail resolve(Long id, Long adminUserId, Outcome outcome, String note) {
        find(id);
        int updated = cases.resolveIfOpen(id, ReviewCase.Status.valueOf(outcome.name()),
                Instant.now().truncatedTo(ChronoUnit.MICROS), adminUserId, note == null || note.isBlank() ? null : note.trim());
        if (updated == 0) {
            throw ApiException.conflict("Case " + id + " is already resolved");
        }
        return detail(id);
    }

    /**
     * What the LLM sees. Wallets are numbers, not names or UPI IDs, and the payer's free-text note is
     * left out: it is user-written text, so it could carry instructions aimed at the model (prompt injection).
     */
    private Map<String, Object> factsFor(ReviewCase c) {
        if (c.getKind() == ReviewCase.Kind.RING) {
            ObjectNode ring = (ObjectNode) parse(c.getRingDetails());
            ring.remove("tx_ids");
            ring.remove("fingerprint");
            return json.convertValue(ring, new TypeReference<Map<String, Object>>() { });
        }
        PaymentTransaction tx = transactions.findById(c.getTransactionId()).orElseThrow();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("amount_paise", tx.getAmountPaise());
        facts.put("payment_status", tx.getStatus().name());
        facts.put("fraud_decision", tx.getFraudDecision() == null ? null : tx.getFraudDecision().name());
        facts.put("fraud_score", tx.getFraudScore());
        facts.put("reasons", parse(tx.getFraudReasons()));
        facts.put("model_version", tx.getFraudModelVersion());
        facts.put("sender_wallet", tx.getSenderWalletId());
        facts.put("receiver_wallet", tx.getReceiverWalletId());
        facts.put("created_at", tx.getCreatedAt().toString());
        return facts;
    }

    // ---- Helpers ----

    private ReviewCase find(Long id) {
        return cases.findById(id).orElseThrow(() -> ApiException.notFound("Case " + id + " not found"));
    }

    private Map<Long, String> upiIds(Set<Long> walletIds) {
        return wallets.findAllById(walletIds).stream().collect(Collectors.toMap(Wallet::getId, Wallet::getUpiId));
    }

    private JsonNode parse(String s) {
        if (s == null) {
            return json.createArrayNode();
        }
        try {
            return json.readTree(s);
        } catch (JsonProcessingException e) {
            return json.createArrayNode();
        }
    }

    private String headline(ReviewCase c, PaymentTransaction tx, Map<Long, String> upi) {
        if (c.getKind() == ReviewCase.Kind.TRANSACTION) {
            if (tx == null) {
                return "Payment";
            }
            String score = tx.getFraudScore() == null ? "" : String.format(" %.2f", tx.getFraudScore());
            return "₹" + Money.format(tx.getAmountPaise()) + " " + upi.get(tx.getSenderWalletId()) + " → "
                    + upi.get(tx.getReceiverWalletId()) + " · " + tx.getFraudDecision() + score;
        }
        JsonNode ring = parse(c.getRingDetails());
        return "Mule ring: " + ring.path("mules").size() + " mules → " + ring.path("collectors").size()
                + " collector(s), " + ring.path("victims").size() + " paying wallets, ₹"
                + Money.format(ring.path("paise_to_collectors").asLong()) + " funnelled";
    }
}
