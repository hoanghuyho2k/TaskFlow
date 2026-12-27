package com.huyho.taskflow.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * In-memory token bucket limiter keyed by an arbitrary string (for example a client IP).
 *
 * <p>Each key may make {@code capacity} requests in a burst, and regains one request
 * every {@code refillPeriod / capacity}. State lives in this JVM, which suits a single
 * instance; a horizontally scaled deployment would move the buckets to Redis.
 */
public class TokenBucketRateLimiter {

    private final long capacity;
    private final double tokensPerNano;
    private final Clock clock;
    private final ConcurrentMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(long capacity, Duration refillPeriod, Clock clock) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be at least 1");
        if (refillPeriod.isZero() || refillPeriod.isNegative()) throw new IllegalArgumentException("refillPeriod must be positive");
        this.capacity = capacity;
        this.tokensPerNano = (double) capacity / refillPeriod.toNanos();
        this.clock = clock;
    }

    /** Consumes one token for {@code key}; the result says whether the request may proceed. */
    public Decision tryConsume(String key) {
        long now = nanos();
        Bucket bucket = buckets.computeIfAbsent(key, ignored -> new Bucket(capacity, now));
        synchronized (bucket) {
            bucket.refill(now);
            if (bucket.tokens >= 1) {
                bucket.tokens -= 1;
                return new Decision(true, (long) bucket.tokens, Duration.ZERO);
            }
            long nanosUntilNext = (long) Math.ceil((1 - bucket.tokens) / tokensPerNano);
            return new Decision(false, 0, Duration.ofNanos(nanosUntilNext));
        }
    }

    /** Drops buckets that have refilled completely; they behave exactly like new ones. */
    public void evictIdle() {
        long now = nanos();
        buckets.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                entry.getValue().refill(now);
                return entry.getValue().tokens >= capacity;
            }
        });
    }

    int trackedKeys() {
        return buckets.size();
    }

    private long nanos() {
        java.time.Instant now = clock.instant();
        return now.getEpochSecond() * 1_000_000_000L + now.getNano();
    }

    private final class Bucket {
        private double tokens;
        private long lastRefill;

        private Bucket(double tokens, long lastRefill) {
            this.tokens = tokens;
            this.lastRefill = lastRefill;
        }

        private void refill(long now) {
            if (now > lastRefill) {
                tokens = Math.min(capacity, tokens + (now - lastRefill) * tokensPerNano);
                lastRefill = now;
            }
        }
    }

    public record Decision(boolean allowed, long remaining, Duration retryAfter) {
        public long retryAfterSeconds() {
            return Math.max(1, (long) Math.ceil(retryAfter.toMillis() / 1000.0));
        }
    }
}
