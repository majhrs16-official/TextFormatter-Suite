package me.majhrs16.suite.syncbukkit;

import java.util.Collection;
import java.util.Objects;
import java.util.function.Consumer;

import me.majhrs16.suite.api.velocity.VelocityBackendTransport;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Bukkit/Spigot plugin-message adapter for the neutral backend transport.
 *
 * <p>Incoming frames are accepted only on the shared Velocity channel and are
 * copied before reaching the engine. Outgoing frames use a single online player
 * as carrier; the adapter never interprets frame contents.</p>
 */
public final class BukkitVelocityTransport implements VelocityBackendTransport {

    public static final String CHANNEL = "textformatter:velocity-sync";
    public static final int MAX_PLUGIN_MESSAGE_BYTES = Messenger.MAX_MESSAGE_SIZE;

    private final Plugin plugin;
    private final Object lock = new Object();

    private Consumer<byte[]> listener;
    private PluginMessageListener incoming;
    private boolean started;

    public BukkitVelocityTransport(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public void start(Consumer<byte[]> listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (lock) {
            if (started) {
                throw new IllegalStateException("Bukkit velocity transport already started");
            }
            Messenger messenger = plugin.getServer().getMessenger();
            if (messenger == null) {
                throw new IllegalStateException("Bukkit messenger is unavailable");
            }
            PluginMessageListener created = (channel, player, message) ->
                receive(channel, player, message);
            boolean incomingRegistered = false;
            try {
                messenger.registerOutgoingPluginChannel(plugin, CHANNEL);
                messenger.registerIncomingPluginChannel(plugin, CHANNEL, created);
                incomingRegistered = true;
                this.listener = listener;
                this.incoming = created;
                started = true;
            } finally {
                if (!incomingRegistered) {
                    try {
                        messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL);
                    } catch (RuntimeException ignored) {
                        // Preserve the original registration failure.
                    }
                }
            }
        }
    }

    private void receive(String channel, Player player, byte[] message) {
        if (!CHANNEL.equals(channel) || player == null || message == null) {
            return;
        }
        Consumer<byte[]> current;
        synchronized (lock) {
            if (!started) {
                return;
            }
            current = listener;
        }
        if (current != null) {
            current.accept(message.clone());
        }
    }

    @Override
    public SendStatus send(byte[] frame) {
        Objects.requireNonNull(frame, "frame");
        if (frame.length > MAX_PLUGIN_MESSAGE_BYTES) {
            return SendStatus.TOO_LARGE;
        }
        Player carrier;
        synchronized (lock) {
            if (!started) {
                throw new IllegalStateException("Bukkit velocity transport is not started");
            }
        }
        Collection<? extends Player> online = plugin.getServer().getOnlinePlayers();
        if (online == null || online.isEmpty()) {
            return SendStatus.NO_CARRIER;
        }
        carrier = null;
        for (Player candidate : online) {
            if (candidate != null) {
                carrier = candidate;
                break;
            }
        }
        if (carrier == null) {
            return SendStatus.NO_CARRIER;
        }
        carrier.sendPluginMessage(plugin, CHANNEL, frame.clone());
        return SendStatus.OK;
    }

    @Override
    public boolean hasCarrier() {
        synchronized (lock) {
            if (!started) {
                return false;
            }
        }
        Collection<? extends Player> online = plugin.getServer().getOnlinePlayers();
        if (online == null || online.isEmpty()) {
            return false;
        }
        for (Player candidate : online) {
            if (candidate != null) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() {
        Consumer<byte[]> ignored;
        PluginMessageListener previous;
        synchronized (lock) {
            if (!started) {
                return;
            }
            started = false;
            ignored = listener;
            listener = null;
            previous = incoming;
            incoming = null;
        }
        Messenger messenger = plugin.getServer().getMessenger();
        if (messenger != null && previous != null) {
            try {
                messenger.unregisterIncomingPluginChannel(plugin, CHANNEL, previous);
            } finally {
                messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL);
            }
        }
        if (ignored != null) {
            // The engine owns the listener; closing stops delivery to it.
            listener = null;
        }
    }
}
