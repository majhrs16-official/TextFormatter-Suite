package me.majhrs16.suite.api.velocity;

import java.util.Set;
import java.util.function.Consumer;

/**
 * Neutral snapshot source for the worlds currently loaded by a backend.
 *
 * <p>Implemented by backend adapters on their server thread. Snapshots are
 * immutable and safe to read from the sync engine; callbacks receive complete
 * new snapshots, never incremental mutations.</p>
 */
public interface VelocityWorldDirectory extends AutoCloseable {

    /** @return snapshot of currently loaded world names. */
    Set<String> loadedWorlds();

    /**
     * Subscribes to snapshot changes.
     *
     * @param listener receives each new immutable snapshot
     * @return handle that cancels the subscription
     */
    AutoCloseable subscribe(Consumer<Set<String>> listener);

    @Override
    void close();
}
