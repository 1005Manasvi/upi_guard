package com.upiguard.payment.transfer;

import com.upiguard.payment.transfer.dto.TransactionResponse;
import com.upiguard.payment.transfer.dto.TransferRequest;
import com.upiguard.payment.transfer.dto.TransferResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferService transferService;

    public TransferController(TransferService transferService) {
        this.transferService = transferService;
    }

    /**
     * Returns 201 for a new payment, 200 with the original payment when the same Idempotency-Key is retried,
     * and 403 with status BLOCKED when the fraud check stopped it. The payer is not told why: the reasons
     * are stored for reviewers, because showing them would teach a fraudster what to change.
     */
    @PostMapping
    public ResponseEntity<TransactionResponse> transfer(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9-]{8,64}$") String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        TransferResult result = transferService.transfer(Long.valueOf(jwt.getSubject()), request, idempotencyKey);
        HttpStatus status = TransactionStatus.BLOCKED.name().equals(result.transaction().status())
                ? HttpStatus.FORBIDDEN
                : result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result.transaction());
    }

    @GetMapping
    public List<TransactionResponse> history(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return transferService.history(Long.valueOf(jwt.getSubject()), page, size);
    }
}
