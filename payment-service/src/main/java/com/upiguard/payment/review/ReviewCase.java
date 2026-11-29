package com.upiguard.payment.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Entity
@Table(name = "review_cases")
public class ReviewCase {

    public enum Kind { TRANSACTION, RING }

    public enum Status { OPEN, CONFIRMED_FRAUD, CLEARED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(nullable = false)
    private double priority;

    @Column(name = "transaction_id", unique = true)
    private UUID transactionId;

    @Column(name = "ring_fingerprint", unique = true, length = 64)
    private String ringFingerprint;

    @Column(name = "ring_details", length = 20000)
    private String ringDetails;

    @Column(length = 20000)
    private String report;

    @Column(name = "report_source", length = 60)
    private String reportSource;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by")
    private Long resolvedBy;

    @Column(name = "resolution_note", length = 500)
    private String resolutionNote;

    protected ReviewCase() {
    }

    private ReviewCase(Kind kind, double priority) {
        this.kind = kind;
        this.status = Status.OPEN;
        this.priority = priority;
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    static ReviewCase forTransaction(UUID transactionId, double priority) {
        ReviewCase c = new ReviewCase(Kind.TRANSACTION, priority);
        c.transactionId = transactionId;
        return c;
    }

    static ReviewCase forRing(String fingerprint, double priority, String detailsJson) {
        ReviewCase c = new ReviewCase(Kind.RING, priority);
        c.ringFingerprint = fingerprint;
        c.ringDetails = detailsJson;
        return c;
    }

    public Long getId() { return id; }
    public Kind getKind() { return kind; }
    public Status getStatus() { return status; }
    public double getPriority() { return priority; }
    public UUID getTransactionId() { return transactionId; }
    public String getRingFingerprint() { return ringFingerprint; }
    public String getRingDetails() { return ringDetails; }
    public String getReport() { return report; }
    public String getReportSource() { return reportSource; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public Long getResolvedBy() { return resolvedBy; }
    public String getResolutionNote() { return resolutionNote; }
}
