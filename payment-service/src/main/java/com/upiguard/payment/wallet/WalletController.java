package com.upiguard.payment.wallet;

import com.upiguard.payment.wallet.dto.TopUpRequest;
import com.upiguard.payment.wallet.dto.WalletResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/wallet")
public class WalletController {

    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @GetMapping
    public WalletResponse myWallet(@AuthenticationPrincipal Jwt jwt) {
        return walletService.getMyWallet(Long.valueOf(jwt.getSubject()));
    }

    @PostMapping("/topup")
    public WalletResponse topUp(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody TopUpRequest request) {
        return walletService.topUp(Long.valueOf(jwt.getSubject()), request.amount());
    }
}
