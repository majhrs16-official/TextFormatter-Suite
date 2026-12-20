package me.majhrs16.suite.syncvelocity;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Bounded nonce replay window; expired entries are pruned before capacity checks. */
public final class ReplayGuard {

    private record Nonce(long high, long low) {
    }

    private final int capacity;
    private final Map<Nonce, Long> seen = new HashMap<>();

    public ReplayGuard(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.capacity = capacity;
    }

    /**
     * Records a nonce if it has not been seen in the active window.
     *
     * @return {@code null} on success or explicit replay/overload error
     */
    public synchronized VelocityErrorCode record(byte[] nonce, long nowMillis, long ttlMillis) {
        if (nonce == null || nonce.length != VelocityFrame.NONCE_BYTES) {
            throw new IllegalArgumentException("nonce must be 16 bytes");
        }
        if (ttlMillis <= 0) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        prune(nowMillis);
        Nonce key = new Nonce(
            java.nio.ByteBuffer.wrap(nonce, 0, 8).getLong(),
            java.nio.ByteBuffer.wrap(nonce, 8, 8).getLong());
        Long expires = seen.get(key);
        if (expires != null && expires > nowMillis) {
            return VelocityErrorCode.REPLAY;
        }
        if (seen.size() >= capacity) {
            return VelocityErrorCode.OVERLOADED;
        }
        long expiry = nowMillis > Long.MAX_VALUE - ttlMillis
            ? Long.MAX_VALUE : nowMillis + ttlMillis;
        seen.put(key, expiry);
        return null;
    }

    public synchronized int size() {
        return seen.size();
    }

    public synchronized void clear() {
        seen.clear();
    }

    private void prune(long nowMillis) {
        Iterator<Map.Entry<Nonce, Long>> iterator = seen.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue() <= nowMillis) {
                iterator.remove();
            }
        }
    }
}
