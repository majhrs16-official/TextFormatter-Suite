package me.majhrs16.suite.performance.regression;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

public record RegressionReport(
        PerformanceSnapshot baseline,
        PerformanceSnapshot current,
        PerformanceRegressionPolicy policy,
        List<RegressionFinding> regressions) {

    public RegressionReport {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(policy, "policy");
        regressions = List.copyOf(Objects.requireNonNull(regressions, "regressions"));
    }

    public boolean passed() {
        return regressions.isEmpty();
    }

    public List<String> alerts() {
        return regressions.stream()
                .map(finding -> String.format(
                        Locale.ROOT,
                        "ALERTA: regresión de %s de %.1f%% (baseline=%.2f, actual=%.2f, umbral=%.1f%%)",
                        finding.metric().label(),
                        finding.regressionRatio() * 100.0d,
                        finding.baseline(),
                        finding.current(),
                        thresholdFor(finding.metric()) * 100.0d))
                .toList();
    }

    private double thresholdFor(PerformanceMetric metric) {
        return switch (metric) {
            case P99_LATENCY -> policy.maxP99RegressionRatio();
            case THROUGHPUT -> policy.maxThroughputRegressionRatio();
            case HEAP_USED -> policy.maxHeapRegressionRatio();
        };
    }
}
