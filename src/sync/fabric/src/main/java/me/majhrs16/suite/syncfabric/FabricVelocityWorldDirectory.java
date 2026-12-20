package me.majhrs16.suite.syncfabric;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;

/**
 * Fabric world-directory adapter publishing immutable loaded-world snapshots.
 *
 * <p>Fabric world events are global and cannot be unregistered; callbacks
 * dispatch through the active directory instance, which is cleared on close.</p>
 */
public final class FabricVelocityWorldDirectory implements VelocityWorldDirectory {

    private static final AtomicBoolean EVENTS_REGISTERED = new AtomicBoolean();
    private static final AtomicReference<FabricVelocityWorldDirectory> ACTIVE =
        new AtomicReference<>();

    private final Object lock = new Object();
    private final Set<String> worlds = new LinkedHashSet<>();
    private final List<Consumer<Set<String>>> subscribers = new CopyOnWriteArrayList<>();

    private volatile Set<String> snapshot = Set.of();
    private volatile boolean closed;

    public FabricVelocityWorldDirectory(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        for (ServerWorld world : server.getWorlds()) {
            String name = worldName(world);
            if (name != null) {
                worlds.add(name);
            }
        }
        snapshot = immutable(worlds);
        ACTIVE.set(this);
        registerEvents();
    }

    private static void registerEvents() {
        if (!EVENTS_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        ServerWorldEvents.LOAD.register((server, world) -> {
            FabricVelocityWorldDirectory current = ACTIVE.get();
            if (current != null) {
                current.worldLoaded(world);
            }
        });
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            FabricVelocityWorldDirectory current = ACTIVE.get();
            if (current != null) {
                current.worldUnloaded(world);
            }
        });
    }

    @Override
    public Set<String> loadedWorlds() {
        if (closed) {
            throw new IllegalStateException("Fabric velocity world directory is closed");
        }
        return snapshot;
    }

    @Override
    public AutoCloseable subscribe(Consumer<Set<String>> listener) {
        Objects.requireNonNull(listener, "listener");
        if (closed) {
            throw new IllegalStateException("Fabric velocity world directory is closed");
        }
        subscribers.add(listener);
        return () -> subscribers.remove(listener);
    }

    void worldLoaded(ServerWorld world) {
        String name = worldName(world);
        if (name == null) {
            return;
        }
        boolean changed;
        Set<String> next;
        synchronized (lock) {
            if (closed) {
                return;
            }
            changed = worlds.add(name);
            next = changed ? immutable(worlds) : null;
            if (changed) {
                snapshot = next;
            }
        }
        if (changed) {
            publish(next);
        }
    }

    void worldUnloaded(ServerWorld world) {
        String name = worldName(world);
        if (name == null) {
            return;
        }
        boolean changed;
        Set<String> next;
        synchronized (lock) {
            if (closed) {
                return;
            }
            changed = worlds.remove(name);
            next = changed ? immutable(worlds) : null;
            if (changed) {
                snapshot = next;
            }
        }
        if (changed) {
            publish(next);
        }
    }

    private static String worldName(ServerWorld world) {
        if (world == null || world.getRegistryKey() == null
                || world.getRegistryKey().getValue() == null) {
            return null;
        }
        String name = world.getRegistryKey().getValue().toString();
        return name.isEmpty() ? null : name;
    }

    private void publish(Set<String> next) {
        for (Consumer<Set<String>> subscriber : subscribers) {
            subscriber.accept(next);
        }
    }

    private static Set<String> immutable(Set<String> values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            worlds.clear();
            snapshot = Set.of();
        }
        ACTIVE.compareAndSet(this, null);
        subscribers.clear();
    }
}
