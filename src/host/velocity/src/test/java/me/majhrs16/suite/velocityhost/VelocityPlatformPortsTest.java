package me.majhrs16.suite.velocityhost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.permission.PermissionSubject;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.util.ProxyVersion;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import net.kyori.adventure.text.Component;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class VelocityPlatformPortsTest {

    @Test
    void reportsProxyInfoAndDelegatesActorQueries() {
        ProxyServer proxy = mock(ProxyServer.class);
        when(proxy.getVersion()).thenReturn(new ProxyVersion("Velocity", "PaperMC", "3.4.0"));
        Actor actor = Actor.console("Velocity", null);
        ActorDirectory directory = mock(ActorDirectory.class);
        when(directory.byName("Alice")).thenReturn(Optional.of(actor));
        when(directory.onlinePlayers()).thenReturn(List.of(actor));
        VelocityPlatformPorts ports = new VelocityPlatformPorts(
            proxy, directory, dispatch(), proxy.getVersion().getVersion(), new Object());

        assertEquals("velocity", ports.info().name());
        assertEquals("3.4.0", ports.info().version());
        assertEquals(Optional.of(actor), ports.findActor("Alice"));
        assertEquals(List.of(actor), ports.onlineActors());
    }

    @Test
    void localDeliveryIsRejectedAndNeverDispatched() {
        ProxyServer proxy = mock(ProxyServer.class);
        ActorDirectory directory = mock(ActorDirectory.class);
        List<Message> dispatched = new ArrayList<>();
        MessageDispatch dispatch = new MessageDispatch() {
            @Override public void dispatch(Message message) { dispatched.add(message); }
            @Override public DispatchOutcome dispatchAndReport(Message message) {
                dispatched.add(message);
                return DispatchOutcome.none();
            }
        };
        VelocityPlatformPorts ports = new VelocityPlatformPorts(
            proxy, directory, dispatch, "3.4.0", new Object());
        Message message = Message.builder().text("hello").build();
        assertThrows(UnsupportedOperationException.class, () -> ports.deliver(message));
        assertTrue(dispatched.isEmpty());

        VelocityChatDelivery chat = new VelocityChatDelivery();
        assertThrows(UnsupportedOperationException.class,
            () -> chat.deliver(null, Component.text("x"), message));
        assertThrows(UnsupportedOperationException.class,
            () -> chat.deliverConsole(Component.text("x")));
        assertThrows(UnsupportedOperationException.class,
            () -> chat.playSound(null, null));
        assertFalse(chat.hasSound("entity.player.levelup"));
    }

    @Test
    void sendsFeedbackAndChecksRealPermissionSubject() {
        ProxyServer proxy = mock(ProxyServer.class);
        ConsoleCommandSource console = mock(ConsoleCommandSource.class);
        when(proxy.getConsoleCommandSource()).thenReturn(console);
        Actor consoleActor = new Actor(null, "Velocity", Actor.ActorKind.CONSOLE, null, console);
        ActorDirectory directory = mock(ActorDirectory.class);
        VelocityPlatformPorts ports = new VelocityPlatformPorts(
            proxy, directory, dispatch(), "3.4.0", new Object());

        ports.send(consoleActor, "line");
        verify(console).sendMessage(Component.text("line"));
        ports.send(null, "ignored");

        PermissionSubject subject = mock(PermissionSubject.class);
        when(subject.hasPermission("suite.admin")).thenReturn(true);
        when(subject.hasPermission("suite.denied")).thenReturn(false);
        Actor player = new Actor(UUID.randomUUID(), "Alice", Actor.ActorKind.PLAYER, null, subject);
        assertTrue(ports.hasPermission(player, "suite.admin"));
        assertFalse(ports.hasPermission(player, "suite.denied"));
        assertTrue(ports.hasPermission(null, null));
        assertFalse(ports.hasPermission(null, "suite.admin"));
        assertFalse(ports.hasPermission(Actor.console("CONSOLE", null), "suite.admin"));
        assertThrows(NullPointerException.class, () -> ports.deliver(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void registersInvokesCompletesPermissionsAndUnregistersCommand() {
        ProxyServer proxy = mock(ProxyServer.class);
        CommandManager manager = mock(CommandManager.class);
        when(proxy.getCommandManager()).thenReturn(manager);
        CommandMeta.Builder builder = mock(CommandMeta.Builder.class);
        CommandMeta meta = mock(CommandMeta.class);
        when(manager.metaBuilder("suite")).thenReturn(builder);
        doReturn(builder).when(builder).aliases(any(String[].class));
        doReturn(builder).when(builder).plugin(any());
        when(builder.build()).thenReturn(meta);

        ActorDirectory directory = mock(ActorDirectory.class);
        Actor playerActor = new Actor(UUID.randomUUID(), "Alice", Actor.ActorKind.PLAYER,
            null, mock(Player.class));
        when(directory.byUuid(playerActor.uuid())).thenReturn(Optional.of(playerActor));
        VelocityPlatformPorts ports = new VelocityPlatformPorts(
            proxy, directory, dispatch(), "3.4.0", new Object());
        List<String> executed = new ArrayList<>();
        PlatformPorts.Command command = new PlatformPorts.Command() {
            @Override public String name() { return "suite"; }
            @Override public List<String> aliases() { return List.of("txf"); }
            @Override public String description() { return "root"; }
            @Override public String permission() { return "suite.admin"; }
            @Override public void execute(Actor sender, List<String> args) {
                executed.add(sender.name() + ":" + String.join(" ", args));
            }
            @Override public List<String> complete(Actor sender, List<String> args) {
                return List.of("help", "list");
            }
        };
        PlatformPorts.Registration registration = ports.registerCommand(command);
        ArgumentCaptor<SimpleCommand> captor = ArgumentCaptor.forClass(SimpleCommand.class);
        verify(manager).register(eq(meta), captor.capture());
        SimpleCommand registered = captor.getValue();

        SimpleCommand.Invocation invocation = mock(SimpleCommand.Invocation.class);
        CommandSource source = mock(CommandSource.class);
        when(invocation.source()).thenReturn(source);
        when(invocation.arguments()).thenReturn(new String[] {"list"});
        registered.execute(invocation);
        assertEquals(List.of("Velocity:list"), executed);
        assertEquals(List.of("help", "list"), registered.suggest(invocation));

        assertFalse(registered.hasPermission(invocation));
        when(source.hasPermission("suite.admin")).thenReturn(true);
        assertTrue(registered.hasPermission(invocation));

        registration.close();
        registration.close();
        verify(manager).unregister(meta);
    }

    private static MessageDispatch dispatch() {
        return new MessageDispatch() {
            @Override public void dispatch(Message message) { }
            @Override public DispatchOutcome dispatchAndReport(Message message) {
                return DispatchOutcome.none();
            }
        };
    }
}
