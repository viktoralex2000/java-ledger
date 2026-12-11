package io.github.viktoralex2000.ledger.controller;

import io.github.viktoralex2000.ledger.config.LedgerProperties;
import io.github.viktoralex2000.ledger.dto.TransferDto;
import io.github.viktoralex2000.ledger.dto.TransferRequest;
import io.github.viktoralex2000.ledger.model.UserEntity;
import io.github.viktoralex2000.ledger.security.RateLimitService;
import io.github.viktoralex2000.ledger.service.IdempotencyService;
import io.github.viktoralex2000.ledger.service.TransferService;
import jakarta.validation.Valid;

import org.springframework.http.RequestEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/transfer")

public class TransferController {
    private final TransferService transferService;
    private final IdempotencyService idempotencyService;
    private final RateLimitService rateLimitService;
    private final LedgerProperties ledgerProperties;

    public TransferController(TransferService transferService,
                              IdempotencyService idempotencyService,
                              RateLimitService rateLimitService,
                              LedgerProperties ledgerProperties) {
        this.transferService = transferService;
        this.idempotencyService = idempotencyService;
        this.rateLimitService = rateLimitService;
        this.ledgerProperties = ledgerProperties;
    }

    @PostMapping("/execute")
    public ResponseEntity<?> transfer(
            @AuthenticationPrincipal UserEntity user,
            @Valid @RequestBody TransferRequest transferRequest,
            @RequestHeader("X-Idempotency-Key") String idempotencyKey) {

        rateLimitService.check("transfer:" + user.getId(),
                ledgerProperties.rateLimit().transferPerMinute(),
                Duration.ofMinutes(1));

        return idempotencyService.execute(
                user.getId(),
                idempotencyKey,
                () -> ResponseEntity.ok(transferService.transfer(user, transferRequest, idempotencyKey))
        );
    }

    @GetMapping("/list")
    public ResponseEntity<List<TransferDto>> list(
            @AuthenticationPrincipal UserEntity user) {
        return ResponseEntity.ok(transferService.list(user.getId()));
    }

    @GetMapping("/get/{transferId}")
    public ResponseEntity<TransferDto> get(
            @AuthenticationPrincipal UserEntity user,
            @PathVariable Long transferId) {
        return ResponseEntity.ok(transferService.get(user.getId(), transferId));
    }
}
