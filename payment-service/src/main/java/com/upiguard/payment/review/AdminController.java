package com.upiguard.payment.review;

import com.upiguard.payment.ledger.Reconciliation;
import com.upiguard.payment.review.CaseViews.CaseDetail;
import com.upiguard.payment.review.CaseViews.CaseSummary;
import com.upiguard.payment.review.CaseViews.ResolveRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Admin-only (see SecurityConfig: /api/admin/** needs the ADMIN role in the JWT). */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final ReviewQueue queue;
    private final RingScanner scanner;
    private final Reconciliation reconciliation;
    private final TrainingLabels trainingLabels;

    public AdminController(ReviewQueue queue, RingScanner scanner, Reconciliation reconciliation,
                           TrainingLabels trainingLabels) {
        this.queue = queue;
        this.scanner = scanner;
        this.reconciliation = reconciliation;
        this.trainingLabels = trainingLabels;
    }

    @GetMapping("/cases")
    public List<CaseSummary> cases(@RequestParam(defaultValue = "OPEN") ReviewCase.Status status,
                                   @RequestParam(defaultValue = "0") @Min(0) int page,
                                   @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return queue.list(status, page, size);
    }

    @GetMapping("/cases/{id}")
    public CaseDetail caseDetail(@PathVariable Long id) {
        return queue.detail(id);
    }

    /** Writes (or rewrites) the investigation report. Takes a few seconds when the LLM is used. */
    @PostMapping("/cases/{id}/report")
    public CaseDetail report(@PathVariable Long id) {
        return queue.generateReport(id);
    }

    @PostMapping("/cases/{id}/resolve")
    public CaseDetail resolve(@AuthenticationPrincipal Jwt jwt, @PathVariable Long id,
                              @Valid @RequestBody ResolveRequest request) {
        return queue.resolve(id, Long.valueOf(jwt.getSubject()), request.outcome(), request.note());
    }

    @PostMapping("/rings/scan")
    public RingScanner.ScanResult scanNow() {
        return scanner.scan();
    }

    /** Resolved cases as labelled training data for the fraud model (see fraud-service/training/retrain.py). */
    @GetMapping("/training-labels")
    public TrainingLabels.Export trainingLabels() {
        return trainingLabels.export();
    }

    /** Checks the books now: cached balances vs ledger sums, and every journal summing to zero. */
    @GetMapping("/ledger/reconciliation")
    public Reconciliation.Report reconcile() {
        return reconciliation.run();
    }
}
