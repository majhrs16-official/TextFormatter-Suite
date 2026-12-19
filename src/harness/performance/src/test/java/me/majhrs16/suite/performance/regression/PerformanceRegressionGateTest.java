package me.majhrs16.suite.performance.regression;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerformanceRegressionGateTest {

    private final PerformanceRegressionGate gate = PerformanceRegressionGate.defaults();
    private final PerformanceSnapshot baseline =
            new PerformanceSnapshot(1_000_000.0d, 1_000.0d, 50_000_000L);

    @Test
    void acceptsMetricsWithinTenPercent() {
        PerformanceSnapshot current =
                new PerformanceSnapshot(1_100_000.0d, 900.0d, 55_000_000L);

        RegressionReport report = gate.evaluate(baseline, current);

        assertTrue(report.passed());
        assertTrue(report.alerts().isEmpty());
    }

    @Test
    void alertsWhenP99RegressesMoreThanTenPercent() {
        PerformanceSnapshot current =
                new PerformanceSnapshot(1_150_000.0d, 1_000.0d, 50_000_000L);

        RegressionReport report = gate.evaluate(baseline, current);

        assertFalse(report.passed());
        assertEquals(1, report.regressions().size());
        assertEquals(PerformanceMetric.P99_LATENCY, report.regressions().get(0).metric());
        assertEquals(0.15d, report.regressions().get(0).regressionRatio(), 0.0001d);
        assertTrue(report.alerts().get(0).contains("latencia p99"));
    }

    @Test
    void alertsWhenThroughputDropsMoreThanTenPercent() {
        PerformanceSnapshot current =
                new PerformanceSnapshot(1_000_000.0d, 850.0d, 50_000_000L);

        RegressionReport report = gate.evaluate(baseline, current);

        assertFalse(report.passed());
        assertEquals(1, report.regressions().size());
        assertEquals(PerformanceMetric.THROUGHPUT, report.regressions().get(0).metric());
        assertTrue(report.alerts().get(0).contains("throughput"));
    }

    @Test
    void alertsWhenHeapGrowsMoreThanTenPercent() {
        PerformanceSnapshot current =
                new PerformanceSnapshot(1_000_000.0d, 1_000.0d, 60_000_000L);

        RegressionReport report = gate.evaluate(baseline, current);

        assertFalse(report.passed());
        assertEquals(1, report.regressions().size());
        assertEquals(PerformanceMetric.HEAP_USED, report.regressions().get(0).metric());
        assertTrue(report.alerts().get(0).contains("heap"));
    }

    @Test
    void supportsIndependentThresholdsPerMetric() {
        PerformanceRegressionPolicy policy =
                new PerformanceRegressionPolicy(0.20d, 0.05d, 0.50d);
        PerformanceSnapshot current =
                new PerformanceSnapshot(1_150_000.0d, 900.0d, 60_000_000L);

        RegressionReport report = gate.evaluate(baseline, current, policy);

        assertFalse(report.passed());
        assertEquals(1, report.regressions().size());
        assertEquals(PerformanceMetric.THROUGHPUT, report.regressions().get(0).metric());
        assertTrue(report.alerts().get(0).contains("umbral=5.0%"));
    }

    @Test
    void validatesSnapshotsAndThresholds() {
        assertThrows(IllegalArgumentException.class,
                () -> new PerformanceSnapshot(Double.NaN, 1.0d, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> new PerformanceSnapshot(-1.0d, 1.0d, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> new PerformanceSnapshot(1.0d, 1.0d, -1L));
        assertThrows(IllegalArgumentException.class,
                () -> new PerformanceRegressionPolicy(-0.01d, 0.10d, 0.10d));
    }
}
