package me.majhrs16.suite.spigothost;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.inworld.InWorldService;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.api.runtime.PlatformHandle;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.MessageRenderer;
import me.majhrs16.suite.api.spi.PlaceholderResolver;
import me.majhrs16.suite.api.spi.SuiteLogger;
import me.majhrs16.suite.api.spi.UserLanguageStore;
import me.majhrs16.suite.runtime.DefaultConfigInstaller;
import me.majhrs16.suite.runtime.SuiteRuntime;
import me.majhrs16.suite.runtime.YamlUserLanguageStore;

import net.kyori.adventure.platform.bukkit.BukkitAudiences;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandMap;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Thin Spigot bootstrap of the suite runtime.
 *
 * <p>This class only creates the platform ports, registers the adapter-owned
 * services and starts {@link SuiteRuntime}. It contains no feature wiring:
 * formatters, translators, routers, sinks and commands live in packages and
 * are resolved by the runtime.</p>
 *
 * <p>Event capture (chat/join/quit/death) belongs to {@code sync-bukkit}; it is
 * intentionally absent here.</p>
 */
public final class TextFormatterSuitePlugin extends JavaPlugin {

    private BukkitAudiences audiences;
    private SuiteRuntime runtime;
    private PlatformPorts.Registration commandRegistration;
    private SpigotInWorldListener inworldListener;

    @Override
    public void onEnable() {
        audiences = BukkitAudiences.create(this);
        SuiteLogger logger = logger();
        Path folder = getDataFolder().toPath();
        DefaultConfigInstaller.install(folder, getClass()::getResourceAsStream, logger);

        AtomicReference<SuiteRuntime> runtimeRef = new AtomicReference<>();
        UserLanguageStore languages = new YamlUserLanguageStore(folder);
        SpigotActorDirectory directory = new SpigotActorDirectory(languages);

        SpigotPlatformPorts ports = new SpigotPlatformPorts(
                this,
                audiences,
                directory,
                new me.majhrs16.suite.api.spi.MessageDispatch() {
                    @Override
                    public void dispatch(me.majhrs16.suite.api.message.Message message) {
                        SuiteRuntime current = runtimeRef.get();
                        if (current == null) {
                            throw new IllegalStateException("SuiteRuntime is not available yet");
                        }
                        current.messageDispatch().dispatch(message);
                    }

                    @Override
                    public me.majhrs16.suite.api.spi.DispatchOutcome dispatchAndReport(
                            me.majhrs16.suite.api.message.Message message) {
                        SuiteRuntime current = runtimeRef.get();
                        if (current == null) {
                            throw new IllegalStateException("SuiteRuntime is not available yet");
                        }
                        return current.messageDispatch().dispatchAndReport(message);
                    }
                },
                commandMap(),
                getServer().getVersion(),
                getName().toLowerCase(java.util.Locale.ROOT));

        SuiteRuntime created = new SuiteRuntime(folder, ports, logger);
        runtimeRef.set(created);
        created.registerPlatformService(ChatDelivery.class, new SpigotChatDelivery(this, audiences));
        created.registerPlatformService(ActorDirectory.class, directory);
        created.registerPlatformService(PermissionChecker.class, ports::hasPermission);
        created.registerPlatformService(UserLanguageStore.class, languages);
        created.registerPlatformService(PlaceholderResolver.class, new SpigotPlaceholderResolver());
        created.registerPlatformService(SuiteLogger.class, logger);
        created.registerPlatformService(PlatformHandle.class, (PlatformHandle) () -> this);

        try {
            created.start();
        } catch (IOException failure) {
            getLogger().severe("Cannot start the suite runtime: " + failure.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        runtime = created;
        commandRegistration = created.registerCommands();
        registerInWorld(created, logger, languages);
        getLogger().info("TextFormatter Suite runtime started");
    }

    @Override
    public void onDisable() {
        if (commandRegistration != null) {
            commandRegistration.close();
            commandRegistration = null;
        }
        if (inworldListener != null) {
            org.bukkit.event.HandlerList.unregisterAll(inworldListener);
            inworldListener = null;
        }
        if (runtime != null) {
            runtime.close();
            runtime = null;
        }
        if (audiences != null) {
            audiences.close();
            audiences = null;
        }
    }

    /** @return the neutral runtime, or {@code null} while the plugin is off. */
    public SuiteRuntime runtime() {
        return runtime;
    }

    private void registerInWorld(SuiteRuntime created, SuiteLogger logger,
                                 UserLanguageStore languages) {
        InWorldService handler = created.services().find(InWorldService.class).orElse(null);
        MessageRenderer renderer = created.services().find(MessageRenderer.class).orElse(null);
        if (handler == null || renderer == null) {
            logger.debug("In-world package is not active; listener not registered");
            return;
        }
        inworldListener = new SpigotInWorldListener(
                handler, renderer, created.messageDispatch(), getServer(), logger,
                languages, created.defaultLanguage());
        getServer().getPluginManager().registerEvents(inworldListener, this);
    }

    private CommandMap commandMap() {
        try {
            Field field = Bukkit.getServer().getClass().getDeclaredField("commandMap");
            field.setAccessible(true);
            return (CommandMap) field.get(Bukkit.getServer());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot access the Bukkit command map", failure);
        }
    }

    private SuiteLogger logger() {
        return new SuiteLogger() {
            @Override public void info(String m, Object... a) { getLogger().info(format(m, a)); }
            @Override public void warn(String m, Object... a) { getLogger().warning(format(m, a)); }
            @Override public void error(String m, Object... a) { getLogger().severe(format(m, a)); }
            @Override public void error(String m, Throwable t) { getLogger().severe(format(m) + " :: " + t); }
            @Override public void debug(String m, Object... a) {
                if (isDebug()) {
                    getLogger().info("[debug] " + format(m, a));
                }
            }
        };
    }

    private static String format(String message, Object... args) {
        return args == null || args.length == 0 ? message : String.format(message, args);
    }

    private boolean isDebug() {
        return Boolean.getBoolean("textformattersuite.debug");
    }

}
