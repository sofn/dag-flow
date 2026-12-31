package com.lesofn.dagflow.api;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** Bounded retry delays with optional symmetric random jitter. */
public record RetryBackoff(Duration initialDelay, Duration maxDelay, double multiplier, double jitter) {
    public RetryBackoff {
        Objects.requireNonNull(initialDelay, "initialDelay");
        Objects.requireNonNull(maxDelay, "maxDelay");
        if (initialDelay.isNegative() || maxDelay.isNegative() || maxDelay.compareTo(initialDelay) < 0
                || !Double.isFinite(multiplier) || multiplier < 1 || !Double.isFinite(jitter) || jitter < 0 || jitter > 1) {
            throw new IllegalArgumentException("Invalid retry backoff");
        }
    }

    public static RetryBackoff exponential(Duration initial, Duration maximum, double jitter) {
        return new RetryBackoff(initial, maximum, 2, jitter);
    }

    /** Delay before the given 1-based retry, capped again after applying jitter. */
    public Duration delay(int retry) {
        if (retry < 1) throw new IllegalArgumentException("retry must be positive");
        double cap = nanos(maxDelay);
        double base = Math.min(cap, nanos(initialDelay) * Math.pow(multiplier, retry - 1));
        double factor = jitter == 0 ? 1 : 1 + ThreadLocalRandom.current().nextDouble(-jitter, jitter);
        return Duration.ofNanos((long) Math.max(0, Math.min(cap, base * factor)));
    }

    private static long nanos(Duration duration) {
        try { return duration.toNanos(); }
        catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
    }
}
