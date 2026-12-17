package me.majhrs16.suite.performance.regression;

/**
 * Snapshot of the three performance signals guarded by the regression gate.
 *
 * @param p99Nanos             99th percentile latency in nanoseconds
 * @param throughputOpsPerSecond measured operations per second
 * @param heapUsedBytes         retained heap after the measured workload
 */
public record PerformanceSnapshot(
        double p99Nanos,
        double throughputOpsPerSecond,
        long heapUsedBytes) {

    public PerformanceSnapshot {
        if (!Double.isFinite(p99Nanos) || p99Nanos < 0.0) {
            throw new IllegalArgumentException("p99Nanos must be finite and >= 0: " + p99Nanos);
        }
        if (!Double.isFinite(throughputOpsPerSecond) || throughputOpsPerSecond < 0.0) {
            throw new IllegalArgumentException(
                    "throughputOpsPerSecond must be finite and >= 0: " + throughputOpsPerSecond);
        }
        if (heapUsedBytes < 0L) {
            throw new IllegalArgumentException("heapUsedBytes must be >= 0: " + heapUsedBytes);
        }
    }
}
