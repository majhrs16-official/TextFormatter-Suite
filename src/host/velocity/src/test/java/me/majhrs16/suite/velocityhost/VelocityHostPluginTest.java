package me.majhrs16.suite.velocityhost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import com.velocitypowered.api.util.ProxyVersion;

import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.runtime.PlatformHandle;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.PlaceholderResolver;
import me.majhrs16.suite.api.spi.UserLanguageStore;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;
import me.majhrs16.suite.runtime.SuiteRuntime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class VelocityHostPluginTest {

    @TempDir
    Path tempDir;

    @Test
    void startsRuntimeRegistersNeutralServicesAndStopsCleanly() {
        ProxyServer proxy = mockProxy();
        CommandManager commands = mock(CommandManager.class);
        CommandMeta meta = mock(CommandMeta.class);
        CommandMeta.Builder builder = mock(CommandMeta.Builder.class);
        when(proxy.getCommandManager()).thenReturn(commands);
        when(commands.metaBuilder("suite")).thenReturn(builder);
        doReturn(builder).when(builder).aliases(any(String[].class));
        doReturn(builder).when(builder).plugin(any());
        when(builder.build()).thenReturn(meta);

        VelocityHostPlugin plugin = new VelocityHostPlugin(
            proxy, tempDir.resolve("velocity-data"));
        plugin.onProxyInitialize(new ProxyInitializeEvent());

        assertNotNull(plugin.runtime());
        assertNotNull(plugin.ports());
        assertNotNull(plugin.transport());
        assertEquals("velocity", plugin.ports().info().name());
        assertEquals("3.4.0", plugin.ports().info().version());
        SuiteRuntime runtime = plugin.runtime();
        assertTrue(runtime.isStarted());
        assertTrue(Files.exists(tempDir.resolve("velocity-data/config/suite/config.yml")));

        assertSame(plugin.transport(),
            runtime.services().find(VelocityProxyTransport.class).orElseThrow());
        ChatDelivery chat = runtime.services().find(ChatDelivery.class).orElseThrow();
        Message message = Message.builder().text("hello").build();
        assertThrows(UnsupportedOperationException.class,
            () -> chat.deliver(Actor.console("Velocity", null), null, message));
        assertThrows(UnsupportedOperationException.class,
            () -> chat.deliverConsole(null));
        assertThrows(UnsupportedOperationException.class,
            () -> chat.playSound(null, null));
        assertFalse(chat.hasSound("entity.player.levelup"));

        PermissionChecker permissions =
            runtime.services().find(PermissionChecker.class).orElseThrow();
        assertFalse(permissions.has(Actor.console("Velocity", null), "suite.admin"));
        assertFalse(permissions.has(null, null));
        assertNotNull(runtime.services().find(ActorDirectory.class).orElseThrow());
        assertNotNull(runtime.services().find(UserLanguageStore.class).orElseThrow());
        PlaceholderResolver placeholders =
            runtime.services().find(PlaceholderResolver.class).orElseThrow();
        assertEquals("same", placeholders.resolve(Actor.console("Velocity", null), "same"));
        assertFalse(placeholders.available());
        PlatformHandle handle = runtime.services().find(PlatformHandle.class).orElseThrow();
        assertSame(proxy, handle.nativeHandle());
        assertThrows(UnsupportedOperationException.class,
            () -> plugin.ports().deliver(message));

        ArgumentCaptor<SimpleCommand> commandCaptor =
            ArgumentCaptor.forClass(SimpleCommand.class);
        verify(commands).register(any(CommandMeta.class), commandCaptor.capture());

        plugin.onProxyShutdown(new ProxyShutdownEvent());
        assertNull(plugin.runtime());
        assertNull(plugin.transport());
        assertFalse(runtime.isStarted());
        verify(commands).unregister(meta);
        plugin.onProxyShutdown(new ProxyShutdownEvent());
    }

    @Test
    void stopBeforeStartAndRepeatStartAreSafe() {
        ProxyServer proxy = mockProxy();
        CommandManager commands = mockCommandManager();
        when(proxy.getCommandManager()).thenReturn(commands);
        VelocityHostPlugin plugin = new VelocityHostPlugin(proxy, tempDir.resolve("data"));
        plugin.stop();
        assertNull(plugin.runtime());
        plugin.start();
        SuiteRuntime first = plugin.runtime();
        plugin.start();
        assertSame(first, plugin.runtime());
        plugin.stop();
        plugin.stop();
        assertFalse(first.isStarted());
    }

    private static CommandManager mockCommandManager() {
        CommandManager commands = mock(CommandManager.class);
        CommandMeta meta = mock(CommandMeta.class);
        CommandMeta.Builder builder = mock(CommandMeta.Builder.class);
        when(commands.metaBuilder(anyString())).thenReturn(builder);
        doReturn(builder).when(builder).aliases(any(String[].class));
        doReturn(builder).when(builder).plugin(any());
        when(builder.build()).thenReturn(meta);
        return commands;
    }

    private static ProxyServer mockProxy() {
        ProxyServer proxy = mock(ProxyServer.class);
        when(proxy.getVersion()).thenReturn(new ProxyVersion("Velocity", "PaperMC", "3.4.0"));
        when(proxy.getAllPlayers()).thenReturn(List.of());
        when(proxy.getAllServers()).thenReturn(List.of());
        when(proxy.getServer(any())).thenReturn(Optional.empty());
        when(proxy.getPlayer(any(String.class))).thenReturn(Optional.empty());
        when(proxy.getEventManager()).thenReturn(mock(EventManager.class));
        when(proxy.getChannelRegistrar()).thenReturn(mock(ChannelRegistrar.class));
        return proxy;
    }
}
