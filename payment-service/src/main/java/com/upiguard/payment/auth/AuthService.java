package com.upiguard.payment.auth;

import com.upiguard.payment.auth.dto.LoginRequest;
import com.upiguard.payment.auth.dto.RegisterRequest;
import com.upiguard.payment.auth.dto.TokenResponse;
import com.upiguard.payment.common.ApiException;
import com.upiguard.payment.ratelimit.TooManyRequestsException;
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
import java.util.concurrent.TimeUnit;

@Service
public class AuthService {

    private static final String UPI_SUFFIX = "@upiguard";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final WalletRepository wallets;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final LoginAttempts loginAttempts;
    private final String dummyHash;

    public AuthService(UserRepository users, WalletRepository wallets,
                       PasswordEncoder passwordEncoder, TokenService tokenService, LoginAttempts loginAttempts) {
        this.users = users;
        this.wallets = wallets;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.loginAttempts = loginAttempts;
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
        String email = normaliseEmail(request.email());
        // Checked before the password: while locked even the right password is refused, or the lock would
        // only slow guessing down. Same answer for registered and unknown emails.
        long lockNanos = loginAttempts.lockRemainingNanos(email);
        if (lockNanos > 0) {
            long minutes = Math.max(1, TimeUnit.NANOSECONDS.toMinutes(lockNanos + 59_999_999_999L));
            throw new TooManyRequestsException("Too many failed login attempts for this account. Try again in "
                    + minutes + (minutes == 1 ? " minute." : " minutes."),
                    TimeUnit.NANOSECONDS.toSeconds(lockNanos + 999_999_999));
        }

        Optional<User> user = users.findByEmail(email);
        // Always run one BCrypt check so response time doesn't reveal whether the email is registered.
        String hash = user.map(User::getPasswordHash).orElse(dummyHash);
        boolean passwordMatches = passwordEncoder.matches(request.password(), hash);
        if (user.isEmpty() || !passwordMatches) {
            loginAttempts.recordFailure(email);
            throw ApiException.unauthorized("Invalid email or password");
        }
        loginAttempts.recordSuccess(email);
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
