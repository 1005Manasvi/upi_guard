package com.upiguard.payment.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Limits per rule. Each is "capacity requests per period" with bursts up to capacity.
 * Login and register are counted per client IP (the caller has no account yet); the rest per user.
 */
@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimitProperties(
        boolean enabled,
        Limit login,
        Limit register,
        Limit money,
        Limit reports,
        Limit api) {

    public record Limit(int capacity, Duration period) {
        public Limit {
            if (capacity < 1 || period == null || period.isNegative() || period.isZero()) {
                throw new IllegalArgumentException("Rate limit needs capacity >= 1 and a positive period");
            }
        }
    }
}
