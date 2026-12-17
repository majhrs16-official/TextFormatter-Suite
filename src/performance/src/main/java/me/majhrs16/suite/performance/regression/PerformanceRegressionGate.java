package me.majhrs16.suite.performance.regression;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Compares two performance snapshots and reports any metric whose degradation
 * is above the configured threshold.
 */
public final class PerformanceRegressionGate {

    private static final PerformanceRegressionGate DEFAULT = new PerformanceRegressionGate();

    public RegressionReport evaluate(PerformanceSnapshot baseline, PerformanceSnapshot current) {
        return evaluate(baseline, current, PerformanceRegressionPolicy.defaults());
    }

    public RegressionReport evaluate(
            PerformanceSnapshot baseline,
            PerformanceSnapshot current,
            PerformanceRegressionPolicy policy) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(policy, "policy");

        List<RegressionFinding> regressions = new ArrayList<>();
        check(regressions, PerformanceMetric.P99_LATENCY,
                baseline.p99Nanos(), current.p99Nanos(),
                higherIsWorse(baseline.p99Nanos(), current.p99Nanos()),
                policy.maxP99RegressionRatio());
        check(regressions, PerformanceMetric.THROUGHPUT,
                baseline.throughputOpsPerSecond(), current.throughputOpsPerSecond(),
                lowerIsWorse(baseline.throughputOpsPerSecond(), current.throughputOpsPerSecond()),
                policy.maxThroughputRegressionRatio());
        check(regressions, PerformanceMetric.HEAP_USED,
                baseline.heapUsedBytes(), current.heapUsedBytes(),
                higherIsWorse(baseline.heapUsedBytes(), current.heapUsedBytes()),
                policy.maxHeapRegressionRatio());
        return new RegressionReport(baseline, current, policy, regressions);
    }

    public static PerformanceRegressionGate defaults() {
        return DEFAULT;
    }

    private static void check(
            List<RegressionFinding> findings,
            PerformanceMetric metric,
            double baseline,
            double current,
            double regressionRatio,
            double threshold) {
        if (regressionRatio > threshold) {
            findings.add(new RegressionFinding(metric, baseline, current, regressionRatio));
        }
    }

    private static double higherIsWorse(double baseline, double current) {
        if (baseline == 0.0d) {
            return current > 0.0d ? Double.POSITIVE_INFINITY : 0.0d;
        }
        return (current - baseline) / baseline;
    }

    private static double lowerIsWorse(double baseline, double current) {
        if (baseline == 0.0d) {
            return 0.0d;
        }
        return (baseline - current) / baseline;
    }
}
