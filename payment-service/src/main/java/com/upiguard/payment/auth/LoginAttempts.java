package com.upiguard.payment.auth;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Locks an account for a while after too many wrong passwords, however many IPs the guesses come from
 * (the per-IP rate limit alone can be dodged by spreading guesses over many addresses).
 *
 * Tracked per email whether or not an account exists, so a lock reveals nothing about which emails are
 * registered. Kept in memory like the rate limits: per instance and lost on restart (Redis for several instances).
 */
public class LoginAttempts {

    private static final int SWEEP_EVERY = 1_000;

    /** failures counts wrong passwords since windowStart; lockedUntil is 0 when not locked. */
    private record State(int failures, long windowStart, long lockedUntil) {
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();
    private final int maxFailures;
    private final long lockNanos;
    private final LongSupplier nanoClock;

    public LoginAttempts(int maxFailures, Duration lockDuration, LongSupplier nanoClock) {
        if (maxFailures < 1 || lockDuration.isNegative() || lockDuration.isZero()) {
            throw new IllegalArgumentException("Lockout needs maxFailures >= 1 and a positive duration");
        }
        this.maxFailures = maxFailures;
        this.lockNanos = lockDuration.toNanos();
        this.nanoClock = nanoClock;
    }

    /** Returns 0 if the account may try to log in, otherwise how many nanoseconds the lock has left. */
    public long lockRemainingNanos(String email) {
        State s = states.get(email);
        if (s == null) return 0;
        long left = s.lockedUntil() - nanoClock.getAsLong();
        return left > 0 ? left : 0;
    }

    /**
     * Counts a wrong password. Failures older than the lock duration are forgotten, so a few typos spread over
     * a day never lock anyone; maxFailures within that window locks the account for the lock duration.
     */
    public void recordFailure(String email) {
        long now = nanoClock.getAsLong();
        if (calls.incrementAndGet() % SWEEP_EVERY == 0) {
            sweep(now);
        }
        states.compute(email, (k, s) -> {
            if (s == null || now - s.windowStart() >= lockNanos) {
                s = new State(0, now, 0);
            }
            int failures = s.failures() + 1;
            if (failures >= maxFailures) {
                // Locked: start a fresh count that begins when the lock ends.
                return new State(0, now + lockNanos, now + lockNanos);
            }
            return new State(failures, s.windowStart(), s.lockedUntil());
        });
    }

    public void recordSuccess(String email) {
        states.remove(email);
    }

    /** Drops entries whose lock has ended and whose failures have aged out. */
    void sweep(long now) {
        states.values().removeIf(s -> s.lockedUntil() <= now && now - s.windowStart() >= lockNanos);
    }

    int size() {
        return states.size();
    }
}
