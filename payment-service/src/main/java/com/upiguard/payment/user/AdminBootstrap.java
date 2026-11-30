package com.upiguard.payment.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Creates the first admin from ADMIN_EMAIL / ADMIN_PASSWORD at startup. Registration always creates
 * USER accounts, so there is no way to make yourself an admin through the public API.
 */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final String email;
    private final String password;

    public AdminBootstrap(UserRepository users, PasswordEncoder passwordEncoder,
                          @Value("${app.admin.email:}") String email,
                          @Value("${app.admin.password:}") String password) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.email = email.trim().toLowerCase(Locale.ROOT);
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isEmpty() || password.isEmpty()) {
            return;
        }
        if (users.existsByEmail(email)) {
            // Never overwrite an existing account's password from config: say so instead of failing silently.
            log.warn("Admin account {} already exists, so ADMIN_PASSWORD was ignored. Log in with that account's "
                    + "existing password, or set ADMIN_EMAIL to a new address.", email);
            return;
        }
        if (password.length() < 12) {
            throw new IllegalStateException("ADMIN_PASSWORD must be at least 12 characters");
        }
        users.save(new User("Admin", email, passwordEncoder.encode(password), Role.ADMIN));
        log.info("Created admin account {}", email);
    }
}
