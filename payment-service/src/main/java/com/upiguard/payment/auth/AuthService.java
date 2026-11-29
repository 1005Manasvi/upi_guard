package com.upiguard.payment.auth;

import com.upiguard.payment.auth.dto.LoginRequest;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.auth.dto.TokenResponse;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.user.Role;
import com.upiguard.payment.user.User;
import com.upiguard.payment.user.UserRepository;
import com.upiguard.payment.wallet.Wallet;
import com.upiguard.payment.wallet.WalletRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Optional;

@Service
public class AuthService {

    private static final String UPI_SUFFIX = "@upiguard";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final WalletRepository wallets;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final String dummyHash;

    public AuthService(UserRepository users, WalletRepository wallets,
                       PasswordEncoder passwordEncoder, TokenService tokenService) {
        this.users = users;
        this.wallets = wallets;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.dummyHash = passwordEncoder.encode("timing-equaliser-not-a-real-password");
    }

    @Transactional
    public TokenResponse register(RegisterRequest request) {
        String email = normaliseEmail(request.email());
        if (users.existsByEmail(email)) {
            throw ApiException.conflict("An account with this email already exists");
        }
        User user = users.save(new User(request.fullName().trim(), email,
                passwordEncoder.encode(request.password()), Role.USER));
        wallets.save(new Wallet(user.getId(), generateUpiId(email)));
        return tokenService.issue(user);
    }

    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest request) {
        Optional<User> user = users.findByEmail(normaliseEmail(request.email()));
        // Always run one BCrypt check so response time doesn't reveal whether the email is registered.
        String hash = user.map(User::getPasswordHash).orElse(dummyHash);
        boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
        if (user.isEmpty() || !passwordMatches) {
            throw ApiException.unauthorized("Invalid email or password");
        }
        return tokenService.issue(user.get());
    }

    private static String normaliseEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String generateUpiId(String email) {
        String base = email.substring(0, email.indexOf('@')).replaceAll("[^a-z0-9.]", "");
        if (base.isEmpty()) {
            base = "user";
        }
        if (base.length() > 30) {
            base = base.substring(0, 30);
        }
        String candidate = base + UPI_SUFFIX;
        while (wallets.existsByUpiId(candidate)) {
            candidate = base + RANDOM.nextInt(1000, 10000) + UPI_SUFFIX;
        }
        return candidate;
    }
}
