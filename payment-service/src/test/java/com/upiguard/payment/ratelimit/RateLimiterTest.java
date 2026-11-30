package com.upiguard.payment.ratelimit;

import com.upiguard.payment.ratelimit.RateLimitProperties.Limit;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final RateLimiter limiter = new RateLimiter(now::get);
    private final Limit threePerMinute = new Limit(3, Duration.ofMinutes(1));

    @Test
    void allowsABurstUpToCapacityThenAsksTheCallerToWait() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute)).isZero();
        }
        long wait = limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute);
        // 3 tokens per minute -> one token every 20 seconds.
        assertThat(TimeUnit.NANOSECONDS.toMillis(wait)).isBetween(19_999L, 20_000L);
    }

    @Test
    void refillsOverTime() {
        for (int i = 0; i < 3; i++) limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute);

        now.addAndGet(Duration.ofSeconds(19).toNanos());
        assertThat(limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute)).isPositive();

        now.addAndGet(Duration.ofSeconds(1).toNanos());
        assertThat(limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute)).isZero();
        assertThat(limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute)).isPositive();
    }

    @Test
    void callersAndRulesHaveSeparateBuckets() {
        for (int i = 0; i < 3; i++) limiter.tryAcquire("login", "ip:1.2.3.4", threePerMinute);

        assertThat(limiter.tryAcquire("login", "ip:5.6.7.8", threePerMinute)).isZero();
        assertThat(limiter.tryAcquire("register", "ip:1.2.3.4", threePerMinute)).isZero();
    }

    @Test
    void sweepDropsOnlyBucketsThatHaveRefilled() {
        limiter.tryAcquire("login", "ip:old", threePerMinute);
        now.addAndGet(Duration.ofSeconds(30).toNanos());
        limiter.tryAcquire("login", "ip:new", threePerMinute);

        // "old" has been refilled for 30 s (full again); "new" just spent a token.
        limiter.sweep(now.get());
        assertThat(limiter.size()).isEqualTo(1);
    }

    @Test
    void mapsRequestsToRules() {
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/auth/login")).isEqualTo("login");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/auth/register")).isEqualTo("register");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/transfers")).isEqualTo("money");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/wallet/topup")).isEqualTo("money");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/admin/cases/42/report")).isEqualTo("reports");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/admin/rings/scan")).isEqualTo("reports");
        assertThat(RateLimitInterceptor.ruleFor("GET", "/api/transfers")).isEqualTo("api");
        assertThat(RateLimitInterceptor.ruleFor("POST", "/api/admin/cases/42/resolve")).isEqualTo("api");
    }
}
