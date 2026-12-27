package com.huyho.taskflow.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class TokenBucketRateLimiterTests {

    /** Manually advanced clock so refill behaviour is deterministic. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public Instant instant() { return now; }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }

    private final MutableClock clock = new MutableClock();
    private final TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(3, Duration.ofMinutes(1), clock);

    @Test
    void allowsABurstUpToCapacityThenRejects() {
        assertThat(limiter.tryConsume("a").remaining()).isEqualTo(2);
        assertThat(limiter.tryConsume("a").allowed()).isTrue();
        assertThat(limiter.tryConsume("a").allowed()).isTrue();
        TokenBucketRateLimiter.Decision rejected = limiter.tryConsume("a");
        assertThat(rejected.allowed()).isFalse();
        // One token returns every 20 seconds (60s / 3).
        assertThat(rejected.retryAfterSeconds()).isEqualTo(20);
    }

    @Test
    void refillsGraduallyAndNeverAboveCapacity() {
        for (int i = 0; i < 3; i++) limiter.tryConsume("a");
        clock.advance(Duration.ofSeconds(20));
        assertThat(limiter.tryConsume("a").allowed()).isTrue();
        assertThat(limiter.tryConsume("a").allowed()).isFalse();
        clock.advance(Duration.ofHours(1));
        for (int i = 0; i < 3; i++) assertThat(limiter.tryConsume("a").allowed()).isTrue();
        assertThat(limiter.tryConsume("a").allowed()).isFalse();
    }

    @Test
    void keysAreIndependent() {
        for (int i = 0; i < 3; i++) limiter.tryConsume("a");
        assertThat(limiter.tryConsume("a").allowed()).isFalse();
        assertThat(limiter.tryConsume("b").allowed()).isTrue();
    }

    @Test
    void evictsOnlyFullyRefilledBuckets() {
        limiter.tryConsume("idle");
        for (int i = 0; i < 3; i++) limiter.tryConsume("busy");
        clock.advance(Duration.ofSeconds(20));
        limiter.evictIdle();
        // "idle" regained its single token and is full again; "busy" still has two to recover.
        assertThat(limiter.trackedKeys()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(40));
        limiter.evictIdle();
        assertThat(limiter.trackedKeys()).isZero();
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new TokenBucketRateLimiter(0, Duration.ofMinutes(1), clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TokenBucketRateLimiter(1, Duration.ZERO, clock))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
