package me.majhrs16.suite.performance.regression;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerformanceProbeTest {

    @Test
    void measuresLatencyThroughputHeapAndWorkloadCalls() throws Exception {
        PerformanceProbe probe = new PerformanceProbe();
        AtomicInteger calls = new AtomicInteger();
        long[] sink = new long[1];

        PerformanceSnapshot snapshot = probe.measure(iteration -> {
            calls.incrementAndGet();
            sink[0] += iteration;
        }, 2, 10);

        assertEquals(12, calls.get());
        assertTrue(Double.isFinite(snapshot.p99Nanos()) && snapshot.p99Nanos() >= 0.0d);
        assertTrue(Double.isFinite(snapshot.throughputOpsPerSecond())
                && snapshot.throughputOpsPerSecond() > 0.0d);
        assertTrue(snapshot.heapUsedBytes() > 0L);
    }

    @Test
    void stableMeasurementRunsAllRoundsAndReturnsValidSnapshot() throws Exception {
        PerformanceProbe probe = new PerformanceProbe();
        AtomicInteger calls = new AtomicInteger();

        PerformanceSnapshot snapshot = probe.measureStable(iteration -> {
            calls.incrementAndGet();
        }, 2, 4, 3);

        assertEquals(14, calls.get());
        assertTrue(Double.isFinite(snapshot.p99Nanos()) && snapshot.p99Nanos() >= 0.0d);
        assertTrue(Double.isFinite(snapshot.throughputOpsPerSecond())
                && snapshot.throughputOpsPerSecond() > 0.0d);
        assertTrue(snapshot.heapUsedBytes() > 0L);
    }

    @Test
    void rejectsInvalidMeasurementParameters() {
        PerformanceProbe probe = new PerformanceProbe();
        assertThrows(NullPointerException.class, () -> probe.measure(null, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> probe.measure(i -> { }, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> probe.measure(i -> { }, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> probe.measureStable(i -> { }, 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> probe.measureStable(i -> { }, 0, 0, 1));
    }
}
