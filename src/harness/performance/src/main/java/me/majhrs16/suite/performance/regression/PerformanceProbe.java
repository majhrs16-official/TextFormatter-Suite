package me.majhrs16.suite.performance.regression;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Objects;

/**
 * Measures p99 latency, throughput and retained heap of a workload.
 */
public final class PerformanceProbe {

    @FunctionalInterface
    public interface Workload {
        void run(int iteration) throws Exception;
    }

    public PerformanceSnapshot measure(
            Workload workload,
            int warmupIterations,
            int measuredIterations) throws Exception {
        return measureStable(workload, warmupIterations, measuredIterations, 1);
    }

    /**
     * Measures several independent windows and reports the median p99 latency
     * and median throughput, damping transient scheduling or GC outliers.
     */
    public PerformanceSnapshot measureStable(
            Workload workload,
            int warmupIterations,
            int measuredIterationsPerRound,
            int rounds) throws Exception {
        Objects.requireNonNull(workload, "workload");
        if (warmupIterations < 0) {
            throw new IllegalArgumentException("warmupIterations must be >= 0: " + warmupIterations);
        }
        if (measuredIterationsPerRound < 1) {
            throw new IllegalArgumentException(
                    "measuredIterationsPerRound must be >= 1: " + measuredIterationsPerRound);
        }
        if (rounds < 1) {
            throw new IllegalArgumentException("rounds must be >= 1: " + rounds);
        }

        for (int i = 0; i < warmupIterations; i++) {
            workload.run(i);
        }

        double[] p99Samples = new double[rounds];
        double[] throughputSamples = new double[rounds];
        for (int round = 0; round < rounds; round++) {
            long[] samples = new long[measuredIterationsPerRound];
            long totalStart = System.nanoTime();
            for (int i = 0; i < measuredIterationsPerRound; i++) {
                long start = System.nanoTime();
                workload.run(i);
                samples[i] = Math.max(0L, System.nanoTime() - start);
            }
            long elapsedNanos = Math.max(1L, System.nanoTime() - totalStart);

            Arrays.sort(samples);
            int p99Index = Math.max(0, (int) Math.ceil(samples.length * 0.99d) - 1);
            p99Samples[round] = samples[p99Index];
            throughputSamples[round] = measuredIterationsPerRound / (elapsedNanos / 1_000_000_000.0d);
        }

        double p99Nanos = median(p99Samples);
        double throughput = median(throughputSamples);
        long heapUsedBytes = retainedHeapBytes();
        return new PerformanceSnapshot(p99Nanos, throughput, heapUsedBytes);
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int middle = sorted.length / 2;
        if ((sorted.length & 1) == 1) {
            return sorted[middle];
        }
        return (sorted[middle - 1] + sorted[middle]) / 2.0d;
    }

    private static long retainedHeapBytes() {
        System.gc();
        try {
            Thread.sleep(5L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
}
