package com.upiguard.payment.transfer;

import com.upiguard.payment.fraud.FraudDecision;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "transactions",
        uniqueConstraints = @UniqueConstraint(name = "uq_sender_idempotency_key",
                columnNames = {"sender_wallet_id", "idempotency_key"}))
public class PaymentTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "sender_wallet_id", nullable = false)
    private Long senderWalletId;

    @Column(name = "receiver_wallet_id", nullable = false)
    private Long receiverWalletId;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status;

    @Column(length = 140)
    private String note;

    @Column(name = "idempotency_key", nullable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "fraud_score")
    private Double fraudScore;

    @Enumerated(EnumType.STRING)
    @Column(name = "fraud_decision", length = 20)
    private FraudDecision fraudDecision;

    /** Top SHAP reasons as JSON, kept for the admin review queue (Phase 3). */
    @Column(name = "fraud_reasons", length = 2000)
    private String fraudReasons;

    /** Which model made the decision, so an old decision can still be explained after retraining. */
    @Column(name = "fraud_model_version", length = 40)
    private String fraudModelVersion;

    /** The raw facts sent to the fraud service (JSON), kept so a resolved case can become a training example. */
    @Column(name = "fraud_features", length = 2000)
    private String fraudFeatures;

    protected PaymentTransaction() {
    }

    public void recordFraudCheck(Double score, FraudDecision decision, String reasonsJson, String modelVersion,
                                 String featuresJson) {
        this.fraudFeatures = featuresJson;
        this.fraudScore = score;
        this.fraudDecision = decision;
        this.fraudReasons = reasonsJson;
        this.fraudModelVersion = modelVersion;
    }

    public Double getFraudScore() {
        return fraudScore;
    }

    public FraudDecision getFraudDecision() {
        return fraudDecision;
    }

    public String getFraudReasons() {
        return fraudReasons;
    }

    public String getFraudModelVersion() {
        return fraudModelVersion;
    }

    public PaymentTransaction(Long senderWalletId, Long receiverWalletId, long amountPaise,
                              TransactionStatus status, String note, String idempotencyKey) {
        this.senderWalletId = senderWalletId;
        this.receiverWalletId = receiverWalletId;
        this.amountPaise = amountPaise;
        this.status = status;
        this.note = note;
        this.idempotencyKey = idempotencyKey;
        // Postgres keeps microseconds; truncating here means the first response and a replay show the same time.
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() {
        return id;
    }

    public Long getSenderWalletId() {
        return senderWalletId;
    }

    public Long getReceiverWalletId() {
        return receiverWalletId;
    }

    public long getAmountPaise() {
        return amountPaise;
    }

    public TransactionStatus getStatus() {
        return status;
    }

    public String getNote() {
        return note;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getFraudFeatures() {
        return fraudFeatures;
    }
}
