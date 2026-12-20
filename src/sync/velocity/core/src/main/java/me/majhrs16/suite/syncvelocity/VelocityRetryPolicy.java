package me.majhrs16.suite.syncvelocity;

import java.util.Objects;

/** Retry policy validated against ADR-039 bounds. */
public record VelocityRetryPolicy(
        long windowMillis,
        int maxAttempts,
        long initialDelayMillis,
        long maxDelayMillis,
        double multiplier) {

    public VelocityRetryPolicy {
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("retry window must be positive");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("max-attempts must be >= 1");
        }
        if (initialDelayMillis <= 0) {
            throw new IllegalArgumentException("initial-delay must be positive");
        }
        if (maxDelayMillis < initialDelayMillis) {
            throw new IllegalArgumentException("max-delay must be >= initial-delay");
        }
        if (!Double.isFinite(multiplier) || multiplier < 1.0) {
            throw new IllegalArgumentException("multiplier must be >= 1");
        }
    }

    /**
     * Exponential delay bounded by {@code max-delay}, with bounded jitter.
     *
     * @param attempt 1-based attempt number
     * @param jitterUnit value in [0,1]; 0.5 is the unjittered midpoint
     */
    public long delayMillis(int attempt, double jitterUnit) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
        if (!(jitterUnit >= 0.0 && jitterUnit <= 1.0)) {
            throw new IllegalArgumentException("jitterUnit must be in [0,1]");
        }
        double base = initialDelayMillis;
        for (int i = 1; i < attempt; i++) {
            base *= multiplier;
            if (base >= maxDelayMillis) {
                base = maxDelayMillis;
                break;
            }
        }
        double jittered = base * (0.8 + 0.4 * jitterUnit);
        return Math.max(1L, Math.min(maxDelayMillis, Math.round(jittered)));
    }

    public static VelocityRetryPolicy defaults() {
        return new VelocityRetryPolicy(30_000L, 6, 250L, 4_000L, 2.0);
    }

    @Override
    public String toString() {
        return "VelocityRetryPolicy{window=" + windowMillis + "ms, attempts=" + maxAttempts + "}";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof VelocityRetryPolicy policy
            && windowMillis == policy.windowMillis
            && maxAttempts == policy.maxAttempts
            && initialDelayMillis == policy.initialDelayMillis
            && maxDelayMillis == policy.maxDelayMillis
            && Double.compare(multiplier, policy.multiplier) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(windowMillis, maxAttempts, initialDelayMillis,
            maxDelayMillis, multiplier);
    }
}
