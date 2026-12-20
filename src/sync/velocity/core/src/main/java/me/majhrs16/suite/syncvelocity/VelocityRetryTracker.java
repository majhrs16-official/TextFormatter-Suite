package me.majhrs16.suite.syncvelocity;

import java.util.Objects;

/**
 * Per-operation retry state.
 *
 * <p>Normal operations stop at {@code max-attempts} or {@code retry.window}.
 * {@code RESULT} retries ignore {@code max-attempts} and stop only at the
 * enclosing results window; callers pass the effective window.</p>
 */
public final class VelocityRetryTracker {

    private final long windowMillis;
    private final int maxAttempts;
    private final VelocityRetryPolicy policy;
    private final boolean unlimitedAttempts;
    private long startedAt = -1L;
    private long nextAttemptAt = -1L;
    private int attempts;

    public VelocityRetryTracker(VelocityRetryPolicy policy, boolean unlimitedAttempts) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.windowMillis = policy.windowMillis();
        this.maxAttempts = policy.maxAttempts();
        this.unlimitedAttempts = unlimitedAttempts;
    }

    public VelocityRetryTracker(VelocityRetryPolicy policy, long customWindowMillis,
                                boolean unlimitedAttempts) {
        this.policy = Objects.requireNonNull(policy, "policy");
        if (customWindowMillis <= 0) {
            throw new IllegalArgumentException("window must be positive");
        }
        this.windowMillis = customWindowMillis;
        this.maxAttempts = policy.maxAttempts();
        this.unlimitedAttempts = unlimitedAttempts;
    }

    public VelocityRetryTracker withWindow(long customWindowMillis) {
        return new VelocityRetryTracker(policy, customWindowMillis, unlimitedAttempts);
    }

    /** Records a sent attempt at {@code nowMillis}. */
    public void onAttempt(long nowMillis, double jitterUnit) {
        if (startedAt < 0) {
            startedAt = nowMillis;
        }
        attempts++;
        long delay = policy.delayMillis(attempts, jitterUnit);
        long candidate = nowMillis > Long.MAX_VALUE - delay
            ? Long.MAX_VALUE : nowMillis + delay;
        nextAttemptAt = candidate;
    }

    public int attempts() {
        return attempts;
    }

    public long startedAt() {
        return startedAt;
    }

    public long nextAttemptAt() {
        return nextAttemptAt;
    }

    /** Whether policy still allows another attempt at {@code nowMillis}. */
    public boolean hasAttemptLeft(long nowMillis) {
        if (attempts == 0) {
            return true;
        }
        if (nowMillis < startedAt) {
            return false;
        }
        if (!unlimitedAttempts && attempts >= maxAttempts) {
            return false;
        }
        return nowMillis - startedAt < windowMillis;
    }

    /** Whether the next scheduled attempt is due and allowed. */
    public boolean retryDue(long nowMillis) {
        return attempts > 0 && hasAttemptLeft(nowMillis) && nowMillis >= nextAttemptAt;
    }

    /** Whether the operation window expired without a terminal response. */
    public boolean timedOut(long nowMillis) {
        return attempts > 0 && (nowMillis < startedAt || nowMillis - startedAt >= windowMillis);
    }

    public boolean unlimitedAttempts() {
        return unlimitedAttempts;
    }
}
