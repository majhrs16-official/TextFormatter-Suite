package me.majhrs16.suite.syncbukkit;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;
import me.majhrs16.suite.api.velocity.VelocityBackendTransport.SendStatus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VelocityAdaptersTest {

    @Test
    void transportRegistersChannelCopiesFramesAndSelectsCarrier() {
        Plugin plugin = mock(Plugin.class);
        Server server = mock(Server.class);
        Messenger messenger = mock(Messenger.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getMessenger()).thenReturn(messenger);
        Player player = mock(Player.class);
        List<Player> online = new ArrayList<>(List.of(player));
        doReturn(online).when(server).getOnlinePlayers();

        BukkitVelocityTransport transport = new BukkitVelocityTransport(plugin);
        assertThrows(IllegalStateException.class, () -> transport.send(new byte[]{1}));
        assertFalse(transport.hasCarrier());

        List<byte[]> received = new ArrayList<>();
        transport.start(received::add);
        verify(messenger).registerOutgoingPluginChannel(
            plugin, BukkitVelocityTransport.CHANNEL);
        ArgumentCaptor<PluginMessageListener> listener =
            ArgumentCaptor.forClass(PluginMessageListener.class);
        verify(messenger).registerIncomingPluginChannel(
            eq(plugin), eq(BukkitVelocityTransport.CHANNEL), listener.capture());
        assertTrue(transport.hasCarrier());
        assertThrows(IllegalStateException.class, () -> transport.start(received::add));

        byte[] inbound = new byte[]{1, 2, 3};
        listener.getValue().onPluginMessageReceived(
            BukkitVelocityTransport.CHANNEL, player, inbound);
        inbound[0] = 9;
        assertEquals(1, received.size());
        assertArrayEquals(new byte[]{1, 2, 3}, received.get(0));
        listener.getValue().onPluginMessageReceived("other:channel", player, inbound);
        listener.getValue().onPluginMessageReceived(
            BukkitVelocityTransport.CHANNEL, null, inbound);
        assertEquals(1, received.size());

        byte[] outbound = new byte[]{4, 5};
        assertEquals(SendStatus.OK, transport.send(outbound));
        ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
        verify(player).sendPluginMessage(
            eq(plugin), eq(BukkitVelocityTransport.CHANNEL), sent.capture());
        assertArrayEquals(new byte[]{4, 5}, sent.getValue());
        assertNotSame(outbound, sent.getValue());
        outbound[0] = 8;
        assertEquals(4, sent.getValue()[0]);

        byte[] tooLarge = new byte[Messenger.MAX_MESSAGE_SIZE + 1];
        assertEquals(SendStatus.TOO_LARGE, transport.send(tooLarge));
        online.clear();
        assertFalse(transport.hasCarrier());
        assertEquals(SendStatus.NO_CARRIER, transport.send(new byte[]{6}));

        transport.close();
        verify(messenger).unregisterIncomingPluginChannel(
            plugin, BukkitVelocityTransport.CHANNEL, listener.getValue());
        verify(messenger).unregisterOutgoingPluginChannel(
            plugin, BukkitVelocityTransport.CHANNEL);
        assertThrows(IllegalStateException.class, () -> transport.send(new byte[]{1}));
        listener.getValue().onPluginMessageReceived(
            BukkitVelocityTransport.CHANNEL, player, new byte[]{1});
        assertEquals(1, received.size());
    }

    @Test
    void worldDirectoryPublishesImmutableChangeSnapshots() {
        Plugin plugin = mock(Plugin.class);
        Server server = mock(Server.class);
        PluginManager pluginManager = mock(PluginManager.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(pluginManager);
        World overworld = world("world");
        when(server.getWorlds()).thenReturn(List.of(overworld));

        BukkitVelocityWorldDirectory directory = new BukkitVelocityWorldDirectory(plugin);
        ArgumentCaptor<Listener> listener = ArgumentCaptor.forClass(Listener.class);
        verify(pluginManager).registerEvents(listener.capture(), eq(plugin));
        assertEquals(Set.of("world"), directory.loadedWorlds());
        assertThrows(UnsupportedOperationException.class,
            () -> directory.loadedWorlds().add("other"));

        List<Set<String>> snapshots = new ArrayList<>();
        AutoCloseable subscription = directory.subscribe(snapshots::add);
        assertTrue(snapshots.isEmpty());
        World nether = world("world_nether");
        WorldLoadEvent loaded = mock(WorldLoadEvent.class);
        when(loaded.getWorld()).thenReturn(nether);
        directory.onWorldLoad(loaded);
        assertEquals(Set.of("world", "world_nether"), directory.loadedWorlds());
        assertEquals(List.of(Set.of("world", "world_nether")), snapshots);
        directory.onWorldLoad(loaded);
        assertEquals(1, snapshots.size());

        WorldUnloadEvent unloaded = mock(WorldUnloadEvent.class);
        when(unloaded.getWorld()).thenReturn(nether);
        directory.onWorldUnload(unloaded);
        assertEquals(Set.of("world"), directory.loadedWorlds());
        assertEquals(2, snapshots.size());
        assertEquals(Set.of("world"), snapshots.get(1));

        try {
            subscription.close();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
        directory.onWorldLoad(loaded);
        assertEquals(2, snapshots.size());

        directory.close();
        assertThrows(IllegalStateException.class, directory::loadedWorlds);
        assertThrows(IllegalStateException.class,
            () -> directory.subscribe(ignored -> { }));
        directory.close();
        directory.onWorldLoad(loaded);
        directory.onWorldUnload(unloaded);
    }

    private static World world(String name) {
        World world = mock(World.class);
        when(world.getName()).thenReturn(name);
        return world;
    }
}
