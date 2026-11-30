package com.upiguard.payment.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class LoginAttemptsTest {

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final LoginAttempts attempts = new LoginAttempts(3, Duration.ofMinutes(15), now::get);

    private void advance(Duration d) {
        now.addAndGet(d.toNanos());
    }

    @Test
    void locksAfterMaxFailuresForTheLockDuration() {
        attempts.recordFailure("a@x.com");
        attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("a@x.com")).isZero();

        attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("a@x.com")).isEqualTo(Duration.ofMinutes(15).toNanos());

        advance(Duration.ofMinutes(14));
        assertThat(attempts.lockRemainingNanos("a@x.com")).isEqualTo(Duration.ofMinutes(1).toNanos());
        advance(Duration.ofMinutes(1));
        assertThat(attempts.lockRemainingNanos("a@x.com")).isZero();
    }

    @Test
    void failuresSpreadOutOverTimeNeverLock() {
        for (int i = 0; i < 10; i++) {
            attempts.recordFailure("a@x.com");
            advance(Duration.ofMinutes(8)); // two typos per 15 minutes, below the limit of 3
            if (i % 2 == 1) advance(Duration.ofMinutes(15));
        }
        assertThat(attempts.lockRemainingNanos("a@x.com")).isZero();
    }

    @Test
    void successClearsTheCount() {
        attempts.recordFailure("a@x.com");
        attempts.recordFailure("a@x.com");
        attempts.recordSuccess("a@x.com");
        attempts.recordFailure("a@x.com");
        attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("a@x.com")).isZero();
    }

    @Test
    void afterALockEndsCountingStartsAgain() {
        for (int i = 0; i < 3; i++) attempts.recordFailure("a@x.com");
        advance(Duration.ofMinutes(15));

        attempts.recordFailure("a@x.com");
        attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("a@x.com")).isZero();
        attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("a@x.com")).isPositive();
    }

    @Test
    void accountsAreIndependent() {
        for (int i = 0; i < 3; i++) attempts.recordFailure("a@x.com");
        assertThat(attempts.lockRemainingNanos("b@x.com")).isZero();
    }

    @Test
    void sweepForgetsOnlyFinishedEntries() {
        for (int i = 0; i < 3; i++) attempts.recordFailure("locked@x.com");
        attempts.recordFailure("old-typo@x.com");
        advance(Duration.ofMinutes(16));
        attempts.recordFailure("fresh@x.com");

        // locked@x.com: lock over but its new window is still open; old-typo: aged out; fresh: just failed.
        attempts.sweep(now.get());
        assertThat(attempts.size()).isEqualTo(2);
    }
}
