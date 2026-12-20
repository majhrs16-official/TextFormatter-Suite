package me.majhrs16.suite.syncbukkit;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;

import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;

/**
 * Bukkit world-directory adapter publishing immutable loaded-world snapshots.
 *
 * <p>World load/unload events mutate the adapter's own set on the server
 * thread; subscribers receive complete snapshots after each real change.</p>
 */
public final class BukkitVelocityWorldDirectory implements VelocityWorldDirectory, Listener {

    private final Plugin plugin;
    private final Object lock = new Object();
    private final Set<String> worlds = new LinkedHashSet<>();
    private final List<Consumer<Set<String>>> subscribers = new CopyOnWriteArrayList<>();

    private volatile Set<String> snapshot = Set.of();
    private volatile boolean closed;

    public BukkitVelocityWorldDirectory(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        List<World> loaded = plugin.getServer().getWorlds();
        if (loaded != null) {
            for (World world : loaded) {
                if (world != null && world.getName() != null && !world.getName().isEmpty()) {
                    worlds.add(world.getName());
                }
            }
        }
        snapshot = immutable(worlds);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public Set<String> loadedWorlds() {
        if (closed) {
            throw new IllegalStateException("Bukkit velocity world directory is closed");
        }
        return snapshot;
    }

    @Override
    public AutoCloseable subscribe(Consumer<Set<String>> listener) {
        Objects.requireNonNull(listener, "listener");
        if (closed) {
            throw new IllegalStateException("Bukkit velocity world directory is closed");
        }
        subscribers.add(listener);
        return () -> subscribers.remove(listener);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        World world = event == null ? null : event.getWorld();
        if (world == null || world.getName() == null || world.getName().isEmpty()) {
            return;
        }
        boolean changed;
        Set<String> next;
        synchronized (lock) {
            if (closed) {
                return;
            }
            changed = worlds.add(world.getName());
            next = changed ? immutable(worlds) : null;
            if (changed) {
                snapshot = next;
            }
        }
        if (changed) {
            publish(next);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        World world = event == null ? null : event.getWorld();
        if (world == null || world.getName() == null) {
            return;
        }
        boolean changed;
        Set<String> next;
        synchronized (lock) {
            if (closed) {
                return;
            }
            changed = worlds.remove(world.getName());
            next = changed ? immutable(worlds) : null;
            if (changed) {
                snapshot = next;
            }
        }
        if (changed) {
            publish(next);
        }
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
        subscribers.clear();
        HandlerList.unregisterAll(this);
    }
}
