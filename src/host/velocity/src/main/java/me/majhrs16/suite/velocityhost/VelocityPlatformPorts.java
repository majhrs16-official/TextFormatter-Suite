package me.majhrs16.suite.velocityhost;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.permission.PermissionSubject;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.runtime.PlatformInfo;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.MessageDispatch;
import net.kyori.adventure.text.Component;

/**
 * Velocity implementation of {@link PlatformPorts}.
 *
 * <p>Plain feedback uses Adventure audiences; command registration adapts the
 * neutral root to Velocity's command manager. Local chat delivery is absent on
 * the proxy and fails explicitly, so a caller can never observe fake success.</p>
 */
public final class VelocityPlatformPorts implements PlatformPorts {

    private final ProxyServer proxy;
    private final ActorDirectory directory;
    private final MessageDispatch dispatch;
    private final String platformVersion;
    private final Object plugin;

    public VelocityPlatformPorts(ProxyServer proxy,
                                 ActorDirectory directory,
                                 MessageDispatch dispatch,
                                 String platformVersion,
                                 Object plugin) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.dispatch = Objects.requireNonNull(dispatch, "dispatch");
        this.platformVersion = Objects.requireNonNull(platformVersion, "platformVersion");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public PlatformInfo info() {
        return PlatformInfo.current("velocity", platformVersion);
    }

    @Override
    public void deliver(Message message) {
        Objects.requireNonNull(message, "message");
        throw new UnsupportedOperationException(
            "Velocity proxy host does not accept local chat delivery");
    }

    @Override
    public void send(Actor recipient, String message) {
        if (recipient == null || message == null) {
            return;
        }
        Object handle = recipient.handle();
        Component component = Component.text(message);
        if (handle instanceof CommandSource source) {
            source.sendMessage(component);
            return;
        }
        if (recipient.isConsole()) {
            CommandSource console = proxy.getConsoleCommandSource();
            if (console != null) {
                console.sendMessage(component);
            }
        }
    }

    @Override
    public Optional<Actor> findActor(String name) {
        return directory.byName(name);
    }

    @Override
    public List<Actor> onlineActors() {
        return directory.onlinePlayers();
    }

    @Override
    public boolean hasPermission(Actor actor, String permission) {
        if (permission == null) {
            return true;
        }
        if (actor == null) {
            return false;
        }
        Object handle = actor.handle();
        if (handle instanceof PermissionSubject subject) {
            return subject.hasPermission(permission);
        }
        return false;
    }

    @Override
    public Registration registerCommand(Command command) {
        Objects.requireNonNull(command, "command");
        CommandManager manager = proxy.getCommandManager();
        if (manager == null) {
            throw new IllegalStateException("Velocity command manager is unavailable");
        }
        String[] aliases = command.aliases().toArray(String[]::new);
        CommandMeta meta = manager.metaBuilder(command.name())
            .aliases(aliases)
            .plugin(plugin)
            .build();
        SimpleCommand velocityCommand = new SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                Actor sender = actorOf(invocation.source());
                String[] raw = invocation.arguments();
                List<String> args = raw == null ? List.of() : List.of(raw);
                command.execute(sender, args);
            }

            @Override
            public List<String> suggest(Invocation invocation) {
                Actor sender = actorOf(invocation.source());
                String[] raw = invocation.arguments();
                List<String> args = raw == null ? List.of() : List.of(raw);
                List<String> suggestions = command.complete(sender, args);
                return suggestions == null ? List.of() : suggestions;
            }

            @Override
            public boolean hasPermission(Invocation invocation) {
                if (command.permission() == null) {
                    return true;
                }
                return VelocityPlatformPorts.this.hasPermission(
                    actorOf(invocation.source()), command.permission());
            }
        };
        manager.register(meta, velocityCommand);
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                manager.unregister(meta);
            }
        };
    }

    private Actor actorOf(CommandSource source) {
        if (source == null) {
            return Actor.unknown("UNKNOWN");
        }
        if (source instanceof Player player) {
            UUID uuid = player.getUniqueId();
            Optional<Actor> mapped = uuid == null ? Optional.empty() : directory.byUuid(uuid);
            if (mapped.isPresent()) {
                return mapped.get();
            }
            String name = player.getUsername();
            return new Actor(uuid, name == null ? "UNKNOWN" : name,
                Actor.ActorKind.PLAYER, null, player);
        }
        return new Actor(null, "Velocity", Actor.ActorKind.CONSOLE, null, source);
    }
}
