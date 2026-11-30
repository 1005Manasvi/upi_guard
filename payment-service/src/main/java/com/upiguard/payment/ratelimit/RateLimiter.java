package com.upiguard.payment.ratelimit;

import com.upiguard.payment.ratelimit.RateLimitProperties.Limit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * One token bucket per (rule, caller). Kept in memory, so limits are per backend instance;
 * several instances would share buckets in Redis instead.
 */
public class RateLimiter {

    private static final int SWEEP_EVERY = 1_000;

    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();
    private final LongSupplier nanoClock;

    public RateLimiter(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** Returns 0 if the request may go ahead, otherwise how many nanoseconds the caller should wait. */
    public long tryAcquire(String rule, String caller, Limit limit) {
        long now = nanoClock.getAsLong();
        if (calls.incrementAndGet() % SWEEP_EVERY == 0) {
            sweep(now);
        }
        return buckets
                .computeIfAbsent(rule + '|' + caller, k -> new TokenBucket(limit.capacity(), limit.period().toNanos(), now))
                .tryConsume(now);
    }

    /** Drops buckets that have refilled completely, so memory tracks recent callers, not every caller ever seen. */
    void sweep(long now) {
        buckets.values().removeIf(b -> b.isFull(now));
    }

    int size() {
        return buckets.size();
    }
}
