package com.upiguard.payment.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.upiguard.payment.transfer.TransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Every few minutes, sends the last N hours of successful payments to the fraud service as a graph and
 * opens a review case for each mule ring it finds. Runs off the payment path: a slow scan never delays a payment.
 */
@Component
public class RingScanner {

    public record ScanResult(int edges, int ringsFound, int casesOpened) {
    }

    private static final Logger log = LoggerFactory.getLogger(RingScanner.class);

    private final TransactionRepository transactions;
    private final CaseIntelClient intel;
    private final ReviewQueue queue;
    private final long windowHours;

    public RingScanner(TransactionRepository transactions, CaseIntelClient intel, ReviewQueue queue,
                       @Value("${app.rings.window-hours:72}") long windowHours) {
        this.transactions = transactions;
        this.intel = intel;
        this.queue = queue;
        this.windowHours = windowHours;
    }

    /**
     * synchronized: the scheduled run and an admin's "scan now" must not insert the same ring twice.
     * That is enough for one instance; with several instances this would need a shared lock (e.g. ShedLock).
     */
    public synchronized ScanResult scan() {
        List<RingEdge> edges = transactions.findGraphEdgesSince(Instant.now().minus(windowHours, ChronoUnit.HOURS));
        if (edges.isEmpty()) {
            return new ScanResult(0, 0, 0);
        }
        JsonNode rings = intel.findRings(edges).path("rings");
        int opened = 0;
        for (JsonNode ring : rings) {
            if (queue.openOrRefreshRing(ring)) {
                opened++;
            }
        }
        log.info("Ring scan: {} payments, {} rings, {} new cases", edges.size(), rings.size(), opened);
        return new ScanResult(edges.size(), rings.size(), opened);
    }

    @Scheduled(initialDelayString = "${app.rings.interval-ms:300000}", fixedDelayString = "${app.rings.interval-ms:300000}")
    void scheduledScan() {
        try {
            scan();
        } catch (RuntimeException e) {
            log.warn("Scheduled ring scan failed: {}", e.getMessage());
        }
    }

    /** Tests turn this off (app.rings.scheduled=false) so no background scan runs mid-test. */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "app.rings.scheduled", havingValue = "true", matchIfMissing = true)
    static class SchedulingConfig {
    }
}
