package com.upiguard.payment.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class LoginLockoutConfig {

    @Bean
    LoginAttempts loginAttempts(@Value("${app.login-lockout.max-failures:5}") int maxFailures,
                                @Value("${app.login-lockout.duration:15m}") Duration duration) {
        return new LoginAttempts(maxFailures, duration, System::nanoTime);
    }
}
