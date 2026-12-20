package me.majhrs16.suite.velocityhost;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import me.majhrs16.suite.api.velocity.TransportException;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;

/**
 * Real Velocity {@link VelocityProxyTransport}.
 *
 * <p>Only frames whose source is a {@link ServerConnection} on the shared
 * plugin-message channel reach the listener; client-sourced traffic is
 * ignored. Sending requires a connected server and a positive Velocity send
 * result, otherwise {@link TransportException} is raised.</p>
 */
public final class VelocityProxyTransportAdapter implements VelocityProxyTransport {

    private final ProxyServer proxy;
    private final Object plugin;
    private final Object lock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<UUID, String> playerServers = new ConcurrentHashMap<>();

    private Listener listener;
    private ChannelIdentifier channel;
    private EventManager eventManager;
    private EventHandler<PluginMessageEvent> pluginMessageHandler;
    private EventHandler<ServerConnectedEvent> serverConnectedHandler;
    private EventHandler<DisconnectEvent> disconnectHandler;
    private boolean started;

    public VelocityProxyTransportAdapter(ProxyServer proxy, Object plugin) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public void start(Listener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (lock) {
            if (closed.get()) {
                throw new IllegalStateException("Velocity transport is closed");
            }
            if (started) {
                throw new IllegalStateException("Velocity transport already started");
            }
            ChannelIdentifier identifier = MinecraftChannelIdentifier.from(CHANNEL);
            ChannelRegistrar registrar = proxy.getChannelRegistrar();
            EventManager manager = proxy.getEventManager();
            if (registrar == null || manager == null) {
                throw new IllegalStateException("Velocity channel/event services unavailable");
            }
            this.listener = listener;
            this.channel = identifier;
            this.eventManager = manager;
            pluginMessageHandler = event -> onPluginMessage(event);
            serverConnectedHandler = event -> onServerConnected(event);
            disconnectHandler = event -> onDisconnect(event);
            boolean registered = false;
            try {
                registrar.register(identifier);
                manager.register(plugin, PluginMessageEvent.class, pluginMessageHandler);
                manager.register(plugin, ServerConnectedEvent.class, serverConnectedHandler);
                manager.register(plugin, DisconnectEvent.class, disconnectHandler);
                registered = true;
                started = true;
            } finally {
                if (!registered) {
                    cleanupLocked();
                }
            }
        }
    }

    private void onPluginMessage(PluginMessageEvent event) {
        Listener current;
        ChannelIdentifier expected;
        synchronized (lock) {
            if (!started || closed.get()) {
                return;
            }
            current = listener;
            expected = channel;
        }
        if (current == null || expected == null
                || !expected.equals(event.getIdentifier())) {
            return;
        }
        if (!(event.getSource() instanceof ServerConnection connection)) {
            return;
        }
        RegisteredServer server = connection.getServer();
        if (server == null || server.getServerInfo() == null) {
            return;
        }
        String sourceServer = server.getServerInfo().getName();
        if (sourceServer == null || sourceServer.isBlank()) {
            return;
        }
        byte[] data = event.getData();
        if (data == null) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        current.onFrame(sourceServer, data.clone());
    }

    private void onServerConnected(ServerConnectedEvent event) {
        Listener current;
        synchronized (lock) {
            if (!started || closed.get()) {
                return;
            }
            current = listener;
        }
        if (current == null || event.getPlayer() == null || event.getServer() == null
                || event.getServer().getServerInfo() == null) {
            return;
        }
        String server = event.getServer().getServerInfo().getName();
        if (server == null || server.isBlank()) {
            return;
        }
        UUID playerId = event.getPlayer().getUniqueId();
        if (playerId != null) {
            playerServers.put(playerId, server);
        }
        current.onServerConnected(server);
    }

    private void onDisconnect(DisconnectEvent event) {
        Listener current;
        synchronized (lock) {
            if (!started || closed.get()) {
                return;
            }
            current = listener;
        }
        Player player = event.getPlayer();
        if (current == null || player == null || player.getUniqueId() == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        String server = playerServers.remove(playerId);
        if (server == null || server.isBlank()) {
            return;
        }
        boolean stillConnected = playerServers.values().stream()
            .anyMatch(server::equals);
        if (!stillConnected) {
            current.onServerDisconnected(server);
        }
    }

    @Override
    public void send(String server, byte[] frame) throws TransportException {
        Objects.requireNonNull(frame, "frame");
        if (server == null || server.isBlank()) {
            throw new TransportException("Server name must not be blank");
        }
        synchronized (lock) {
            if (closed.get()) {
                throw new TransportException("Velocity transport is closed");
            }
            if (!started || channel == null) {
                throw new TransportException("Velocity transport is not started");
            }
        }
        RegisteredServer registered = proxy.getServer(server).orElse(null);
        if (registered == null || registered.getServerInfo() == null) {
            throw new TransportException("UNKNOWN_SERVER: " + server);
        }
        Collection<Player> connected = registered.getPlayersConnected();
        if (connected == null || connected.isEmpty()) {
            throw new TransportException("SERVER_OFFLINE: " + server);
        }
        boolean sent = registered.sendPluginMessage(channel, frame);
        if (!sent) {
            throw new TransportException("Velocity rejected plugin frame for " + server);
        }
    }

    @Override
    public Set<String> registeredServers() {
        Collection<RegisteredServer> servers = proxy.getAllServers();
        if (servers == null) {
            return Set.of();
        }
        Set<String> names = new TreeSet<>();
        for (RegisteredServer server : servers) {
            if (server != null && server.getServerInfo() != null) {
                String name = server.getServerInfo().getName();
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        return Collections.unmodifiableSet(names);
    }

    @Override
    public boolean isConnected(String server) {
        if (server == null || server.isBlank()) {
            return false;
        }
        RegisteredServer registered = proxy.getServer(server).orElse(null);
        if (registered == null) {
            return false;
        }
        Collection<Player> players = registered.getPlayersConnected();
        return players != null && !players.isEmpty();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            synchronized (lock) {
                cleanupLocked();
            }
        }
    }

    private void cleanupLocked() {
        if (eventManager != null) {
            if (pluginMessageHandler != null) {
                eventManager.unregister(plugin, pluginMessageHandler);
            }
            if (serverConnectedHandler != null) {
                eventManager.unregister(plugin, serverConnectedHandler);
            }
            if (disconnectHandler != null) {
                eventManager.unregister(plugin, disconnectHandler);
            }
        }
        if (channel != null) {
            ChannelRegistrar registrar = proxy.getChannelRegistrar();
            if (registrar != null) {
                registrar.unregister(channel);
            }
        }
        started = false;
        listener = null;
        channel = null;
        eventManager = null;
        pluginMessageHandler = null;
        serverConnectedHandler = null;
        disconnectHandler = null;
        playerServers.clear();
    }
}
