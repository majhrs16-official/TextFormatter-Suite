package me.majhrs16.suite.performance.regression;

/**
 * Maximum allowed regression ratios for each measured performance metric.
 *
 * <p>Ratios are fractions: {@code 0.10} means 10 %. A metric regresses only
 * when its degradation is strictly greater than its configured ratio.</p>
 */
public record PerformanceRegressionPolicy(
        double maxP99RegressionRatio,
        double maxThroughputRegressionRatio,
        double maxHeapRegressionRatio) {

    public static final double DEFAULT_MAX_REGRESSION_RATIO = 0.10d;

    public PerformanceRegressionPolicy {
        validateRatio("maxP99RegressionRatio", maxP99RegressionRatio);
        validateRatio("maxThroughputRegressionRatio", maxThroughputRegressionRatio);
        validateRatio("maxHeapRegressionRatio", maxHeapRegressionRatio);
    }

    public static PerformanceRegressionPolicy defaults() {
        return new PerformanceRegressionPolicy(
                DEFAULT_MAX_REGRESSION_RATIO,
                DEFAULT_MAX_REGRESSION_RATIO,
                DEFAULT_MAX_REGRESSION_RATIO);
    }

    public static PerformanceRegressionPolicy uniform(double maxRegressionRatio) {
        return new PerformanceRegressionPolicy(
                maxRegressionRatio, maxRegressionRatio, maxRegressionRatio);
    }

    private static void validateRatio(String name, double ratio) {
        if (!Double.isFinite(ratio) || ratio < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and >= 0: " + ratio);
        }
    }
}
