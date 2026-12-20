package me.majhrs16.suite.syncvelocity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe counters exposed by the Velocity federation role.
 *
 * <p>Names are stable dotted keys (for example {@code frames.recv}, {@code
 * frames.sent}, {@code nack.route}, {@code result.DELIVERED}). Counters never
 * contain message content or secret material.</p>
 */
public final class VelocityMetrics {

    private final ConcurrentHashMap<String, LongAdder> counters = new ConcurrentHashMap<>();

    public void increment(String name) {
        increment(name, 1L);
    }

    public void increment(String name, long amount) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("metric name must not be blank");
        }
        if (amount < 0) {
            throw new IllegalArgumentException("counter delta must not be negative");
        }
        if (amount != 0) {
            counters.computeIfAbsent(name, ignored -> new LongAdder()).add(amount);
        }
    }

    public long count(String name) {
        LongAdder adder = counters.get(name);
        return adder == null ? 0L : adder.sum();
    }

    public Map<String, Long> snapshot() {
        Map<String, Long> sorted = new LinkedHashMap<>();
        counters.keySet().stream().sorted().forEach(name ->
            sorted.put(name, counters.get(name).sum()));
        return Collections.unmodifiableMap(sorted);
    }

    public void clear() {
        counters.clear();
    }
}
