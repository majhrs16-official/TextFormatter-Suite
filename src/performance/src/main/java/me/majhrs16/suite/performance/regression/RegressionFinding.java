package me.majhrs16.suite.performance.regression;

import java.util.Objects;

public record RegressionFinding(
        PerformanceMetric metric,
        double baseline,
        double current,
        double regressionRatio) {

    public RegressionFinding {
        Objects.requireNonNull(metric, "metric");
        if (Double.isNaN(baseline) || baseline < 0.0) {
            throw new IllegalArgumentException("baseline must be >= 0");
        }
        if (Double.isNaN(current) || current < 0.0) {
            throw new IllegalArgumentException("current must be >= 0");
        }
        if (Double.isNaN(regressionRatio) || regressionRatio < 0.0) {
            throw new IllegalArgumentException("regressionRatio must be >= 0");
        }
    }
}
