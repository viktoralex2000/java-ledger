package io.github.viktoralex2000.ledger.controller;

import io.github.viktoralex2000.ledger.dto.CreateWalletRequest;
import io.github.viktoralex2000.ledger.dto.LedgerEntryDto;
import io.github.viktoralex2000.ledger.dto.PageResponse;
import io.github.viktoralex2000.ledger.dto.WalletDto;
import io.github.viktoralex2000.ledger.model.UserEntity;
import io.github.viktoralex2000.ledger.repository.LedgerEntryRepository;
import io.github.viktoralex2000.ledger.service.WalletService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/wallet")

public class WalletController {
    private final WalletService walletService;
    private final LedgerEntryRepository ledgerEntryRepository;

    public WalletController(WalletService walletService, LedgerEntryRepository ledgerEntryRepository) {
        this.walletService = walletService;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @PostMapping("/create")
    public ResponseEntity<WalletDto> create(
            @AuthenticationPrincipal UserEntity user,
            @Valid @RequestBody CreateWalletRequest createWalletRequest) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(walletService.create(user.getId(), createWalletRequest));
    }

    @GetMapping("/list")
    public ResponseEntity<List<WalletDto>> list(@AuthenticationPrincipal UserEntity user) {
        return null;
    }

    @GetMapping("/get/{walletId}")
    public ResponseEntity<WalletDto> get(
            @AuthenticationPrincipal UserEntity user,
            @PathVariable Long walletId) {
        return null;
    }

    @GetMapping("/ledger/{walletId}")
    public ResponseEntity<PageResponse<LedgerEntryDto>> ledger(
            @AuthenticationPrincipal UserEntity user,
            @PathVariable Long walletId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return null;
    }
}
