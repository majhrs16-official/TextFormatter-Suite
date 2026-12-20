package me.majhrs16.suite.syncvelocity;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Bounded TTL store that never evicts live entries.
 *
 * <p>Expired entries are pruned before capacity checks. A full live store
 * rejects explicitly; callers translate that into {@code OVERLOADED} or
 * {@code QUEUE_FULL} without delivering.</p>
 */
public final class VelocityDedupStore<K, V> implements AutoCloseable {

    public static final class FullException extends Exception {
        public FullException(String message) {
            super(message);
        }
    }

    private record Entry<V>(V value, long expiresAt) {
    }

    private final int maxEntries;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<K, Entry<V>> entries = new LinkedHashMap<>();

    public VelocityDedupStore(int maxEntries, long ttlMillis, LongSupplier clock) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1");
        }
        if (ttlMillis <= 0) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.maxEntries = maxEntries;
        this.ttlMillis = ttlMillis;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** @return existing live value, or empty without inserting. */
    public synchronized java.util.Optional<V> find(K key) {
        Objects.requireNonNull(key, "key");
        prune(clock.getAsLong());
        Entry<V> entry = entries.get(key);
        return entry == null ? java.util.Optional.empty() : java.util.Optional.of(entry.value());
    }

    /**
     * Returns existing live value or inserts the supplied one.
     *
     * @throws FullException when the store is full of unexpired entries
     */
    public synchronized V getOrCreate(K key, Supplier<V> factory) throws FullException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(factory, "factory");
        long now = clock.getAsLong();
        prune(now);
        Entry<V> existing = entries.get(key);
        if (existing != null) {
            return existing.value();
        }
        if (entries.size() >= maxEntries) {
            throw new FullException("dedup store is full");
        }
        V value = Objects.requireNonNull(factory.get(), "factory returned null");
        entries.put(key, new Entry<>(value, expiry(now)));
        return value;
    }

    public synchronized void put(K key, V value) throws FullException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        long now = clock.getAsLong();
        prune(now);
        Entry<V> existing = entries.get(key);
        if (existing == null && entries.size() >= maxEntries) {
            throw new FullException("dedup store is full");
        }
        entries.put(key, new Entry<>(value, expiry(now)));
    }

    public synchronized int size() {
        prune(clock.getAsLong());
        return entries.size();
    }

    public synchronized void pruneExpired(long nowMillis) {
        prune(nowMillis);
    }

    @Override
    public synchronized void close() {
        entries.clear();
    }

    private long expiry(long nowMillis) {
        return nowMillis > Long.MAX_VALUE - ttlMillis
            ? Long.MAX_VALUE : nowMillis + ttlMillis;
    }

    private void prune(long nowMillis) {
        Iterator<Map.Entry<K, Entry<V>>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().expiresAt() <= nowMillis) {
                iterator.remove();
            }
        }
    }
}
