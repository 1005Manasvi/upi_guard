package com.upiguard.payment.ratelimit;

/**
 * Classic token bucket: holds up to {@code capacity} tokens and refills continuously at
 * {@code capacity / periodNanos}. Each request takes one token; an empty bucket means "too many requests".
 * A burst of {@code capacity} requests is allowed, then requests are paced at the refill rate.
 */
final class TokenBucket {

    private final int capacity;
    private final double tokensPerNano;
    private double tokens;
    private long lastRefill;

    TokenBucket(int capacity, long periodNanos, long now) {
        this.capacity = capacity;
        this.tokensPerNano = (double) capacity / periodNanos;
        this.tokens = capacity;
        this.lastRefill = now;
    }

    /** Takes a token. Returns 0 if allowed, otherwise the nanoseconds until a token will be available. */
    synchronized long tryConsume(long now) {
        refill(now);
        if (tokens >= 1) {
            tokens -= 1;
            return 0;
        }
        return (long) Math.ceil((1 - tokens) / tokensPerNano);
    }

    /** A bucket that has refilled completely behaves exactly like a new one, so it can be dropped. */
    synchronized boolean isFull(long now) {
        refill(now);
        return tokens >= capacity;
    }

    private void refill(long now) {
        long elapsed = now - lastRefill;
        if (elapsed > 0) {
            tokens = Math.min(capacity, tokens + elapsed * tokensPerNano);
            lastRefill = now;
        }
    }
}
