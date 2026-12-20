package me.majhrs16.suite.velocityhost;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.ChannelMessageSink;
import com.velocitypowered.api.proxy.messages.ChannelMessageSource;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;

import org.junit.jupiter.api.Test;

class VelocityProxyTransportAdapterTest {

    private static final ChannelIdentifier CHANNEL =
        MinecraftChannelIdentifier.from("textformatter:velocity-sync");

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void authenticatesServerSourceAndForwardsOnlyChannelFrames() {
        ProxyServer proxy = mock(ProxyServer.class);
        ChannelRegistrar registrar = mock(ChannelRegistrar.class);
        EventManager events = mock(EventManager.class);
        when(proxy.getChannelRegistrar()).thenReturn(registrar);
        when(proxy.getEventManager()).thenReturn(events);
        Map<Class<?>, EventHandler<?>> handlers = new HashMap<>();
        doAnswer(invocation -> {
            handlers.put(invocation.getArgument(1), invocation.getArgument(2));
            return null;
        }).when(events).register(any(), any(Class.class), any(EventHandler.class));

        VelocityProxyTransportAdapter adapter =
            new VelocityProxyTransportAdapter(proxy, new Object());
        List<String> frames = new ArrayList<>();
        VelocityProxyTransportAdapterHolder listener = new VelocityProxyTransportAdapterHolder(frames);
        adapter.start(listener);

        verify(registrar).register(CHANNEL);
        assertTrue(handlers.containsKey(PluginMessageEvent.class));
        EventHandler pluginHandler = handlers.get(PluginMessageEvent.class);

        RegisteredServer survival = registered("survival", List.of());
        ServerConnection connection = mock(ServerConnection.class);
        when(connection.getServer()).thenReturn(survival);
        ChannelMessageSink target = mock(ChannelMessageSink.class);
        byte[] payload = {1, 2, 3};
        PluginMessageEvent valid = new PluginMessageEvent(
            connection, target, CHANNEL, payload);
        pluginHandler.execute(valid);
        assertEquals(List.of("survival:3"), frames);
        assertArrayEquals(payload, listener.lastBytes);

        PluginMessageEvent wrongChannel = new PluginMessageEvent(
            connection, target, MinecraftChannelIdentifier.create("other", "channel"),
            new byte[] {9});
        pluginHandler.execute(wrongChannel);
        assertEquals(1, frames.size());

        ChannelMessageSource client = mock(ChannelMessageSource.class);
        PluginMessageEvent fromClient = new PluginMessageEvent(client, target, CHANNEL,
            new byte[] {7});
        pluginHandler.execute(fromClient);
        assertEquals(1, frames.size());

        adapter.close();
        verify(registrar).unregister(CHANNEL);
        verify(events, org.mockito.Mockito.times(3)).unregister(any(), any(EventHandler.class));
        assertThrows(IllegalStateException.class, () -> adapter.start(listener));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void tracksConnectedServerLifecycleAndDisconnectsLastPlayer() {
        ProxyServer proxy = mock(ProxyServer.class);
        ChannelRegistrar registrar = mock(ChannelRegistrar.class);
        EventManager events = mock(EventManager.class);
        when(proxy.getChannelRegistrar()).thenReturn(registrar);
        when(proxy.getEventManager()).thenReturn(events);
        Map<Class<?>, EventHandler<?>> handlers = new HashMap<>();
        doAnswer(invocation -> {
            handlers.put(invocation.getArgument(1), invocation.getArgument(2));
            return null;
        }).when(events).register(any(), any(Class.class), any(EventHandler.class));

        VelocityProxyTransportAdapter adapter =
            new VelocityProxyTransportAdapter(proxy, new Object());
        VelocityProxyTransportAdapterHolder listener = new VelocityProxyTransportAdapterHolder(
            new ArrayList<>());
        adapter.start(listener);

        RegisteredServer survival = registered("survival", List.of());
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        Player alice = player(aliceId, "Alice");
        Player bob = player(bobId, "Bob");
        EventHandler connected = handlers.get(ServerConnectedEvent.class);
        EventHandler disconnect = handlers.get(DisconnectEvent.class);

        connected.execute(new ServerConnectedEvent(alice, survival, null));
        connected.execute(new ServerConnectedEvent(bob, survival, null));
        assertEquals(List.of("connected:survival", "connected:survival"), listener.events);

        disconnect.execute(new DisconnectEvent(alice, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        assertEquals(2, listener.events.size());
        disconnect.execute(new DisconnectEvent(bob, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        assertEquals(List.of("connected:survival", "connected:survival",
            "disconnected:survival"), listener.events);
        adapter.close();
    }

    @Test
    void sendsOnlyToConnectedRegisteredServerAndReportsExplicitFailures() throws Exception {
        ProxyServer proxy = mock(ProxyServer.class);
        ChannelRegistrar registrar = mock(ChannelRegistrar.class);
        EventManager events = mock(EventManager.class);
        when(proxy.getChannelRegistrar()).thenReturn(registrar);
        when(proxy.getEventManager()).thenReturn(events);

        Player player = player(UUID.randomUUID(), "Alice");
        RegisteredServer survival = registered("survival", List.of(player));
        RegisteredServer empty = registered("empty", List.of());
        when(proxy.getServer("survival")).thenReturn(Optional.of(survival));
        when(proxy.getServer("empty")).thenReturn(Optional.of(empty));
        when(proxy.getServer("missing")).thenReturn(Optional.empty());
        when(proxy.getAllServers()).thenReturn(List.of(survival, empty));
        when(survival.sendPluginMessage(eq(CHANNEL), any(byte[].class))).thenReturn(true);

        VelocityProxyTransportAdapter adapter =
            new VelocityProxyTransportAdapter(proxy, new Object());
        assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send("survival", new byte[] {1}));
        adapter.start(new VelocityProxyTransportAdapterHolder(new ArrayList<>()));

        assertEquals(Set.of("empty", "survival"), adapter.registeredServers());
        assertTrue(adapter.isConnected("survival"));
        assertFalse(adapter.isConnected("empty"));
        assertFalse(adapter.isConnected("missing"));
        assertFalse(adapter.isConnected(null));

        byte[] frame = {4, 5, 6};
        adapter.send("survival", frame);
        verify(survival).sendPluginMessage(CHANNEL, frame);

        assertTrue(assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send("empty", frame)).getMessage().startsWith("SERVER_OFFLINE:"));
        assertTrue(assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send("missing", frame)).getMessage().startsWith("UNKNOWN_SERVER:"));
        assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send(" ", frame));

        when(survival.sendPluginMessage(eq(CHANNEL), any(byte[].class))).thenReturn(false);
        assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send("survival", frame));

        adapter.close();
        assertThrows(me.majhrs16.suite.api.velocity.TransportException.class,
            () -> adapter.send("survival", frame));
        verify(registrar).unregister(CHANNEL);
    }

    private static RegisteredServer registered(String name, List<Player> players) {
        RegisteredServer server = mock(RegisteredServer.class);
        when(server.getServerInfo()).thenReturn(
            new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565)));
        when(server.getPlayersConnected()).thenReturn(players);
        return server;
    }

    private static Player player(UUID id, String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getUsername()).thenReturn(name);
        return player;
    }

    private static final class VelocityProxyTransportAdapterHolder
            implements me.majhrs16.suite.api.velocity.VelocityProxyTransport.Listener {

        private final List<String> frames;
        private final List<String> events = new ArrayList<>();
        private byte[] lastBytes;

        private VelocityProxyTransportAdapterHolder(List<String> frames) {
            this.frames = frames;
        }

        @Override
        public void onFrame(String sourceServer, byte[] frame) {
            frames.add(sourceServer + ":" + frame.length);
            lastBytes = frame;
        }

        @Override
        public void onServerConnected(String server) {
            events.add("connected:" + server);
        }

        @Override
        public void onServerDisconnected(String server) {
            events.add("disconnected:" + server);
        }
    }
}
