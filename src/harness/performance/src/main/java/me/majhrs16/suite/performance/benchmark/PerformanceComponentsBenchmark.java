package me.majhrs16.suite.performance.benchmark;

import me.majhrs16.suite.performance.optimization.CacheOptimizer;
import me.majhrs16.suite.performance.optimization.MemoryOptimizer;
import me.majhrs16.suite.performance.profiling.PerformanceProfiler;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

import java.util.concurrent.TimeUnit;

/**
 * JMH benchmarks for the performance module's own hot paths.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class PerformanceComponentsBenchmark {

    private CacheOptimizer<String, String> cache;
    private MemoryOptimizer.ObjectPool<StringBuilder> pool;
    private PerformanceProfiler profiler;

    @Setup(Level.Trial)
    public void setup() {
        cache = new CacheOptimizer<>(null, 512, CacheOptimizer.EvictionPolicy.LRU, 60_000L);
        cache.put("hot", "formatted-message");
        pool = new MemoryOptimizer.ObjectPool<>(() -> new StringBuilder(32), 64);
        profiler = new PerformanceProfiler();
    }

    @Benchmark
    public String cacheHit() {
        return cache.getOrCompute("hot", () -> "miss");
    }

    @Benchmark
    public String cachePutAndGet() {
        cache.put("rotating", "value");
        return cache.get("rotating").orElse("missing");
    }

    @Benchmark
    public String objectPoolRoundTrip() {
        StringBuilder builder = pool.acquire();
        builder.setLength(0);
        builder.append("message");
        String value = builder.toString();
        pool.release(builder);
        return value;
    }

    @Benchmark
    public void profilerRecord() {
        profiler.recordMethodExecution("pipeline.stage", 1_000L);
    }

    @Benchmark
    @BenchmarkMode(Mode.Throughput)
    @OutputTimeUnit(TimeUnit.SECONDS)
    @Threads(4)
    public String concurrentCacheRead() {
        return cache.getOrCompute("hot", () -> "miss");
    }
}
