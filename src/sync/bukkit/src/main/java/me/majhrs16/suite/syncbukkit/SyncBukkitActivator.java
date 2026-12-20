package me.majhrs16.suite.syncbukkit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.inworld.InWorldService;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.runtime.PlatformHandle;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.SyncSink;
import me.majhrs16.suite.api.spi.UserLanguageStore;
import me.majhrs16.suite.api.velocity.VelocityBackendTransport;
import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;
import me.majhrs16.suite.synccommon.LocalSyncSink;
import me.majhrs16.suite.synccommon.SyncEventProcessor;

import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;

/**
 * Runtime activator of the {@code sync-bukkit} package.
 *
 * <p>The package owns the Bukkit chat/join/quit/death listeners. It resolves
 * the native {@link Plugin} through {@link PlatformHandle}, registers the
 * listener in {@code start()} and unregisters it in {@code stop()}. The host
 * JAR contains no event handler.</p>
 */
public final class SyncBukkitActivator implements ModuleActivator {

    private BukkitChatListener listener;
    private InWorldHandler inWorldHandler;
    private BukkitVelocityTransport velocityTransport;
    private BukkitVelocityWorldDirectory velocityDirectory;

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-bukkit")
                .version(SemVer.of(1, 0, 0))
                .contractVersion(SemVer.of(1, 0, 0))
                .jvmRange(21, 0)
                .provide(Capability.of("sync-bukkit", SemVer.of(1, 0, 0)))
                .provide(Capability.of("sync-sink", SemVer.of(1, 0, 0)))
                .provide(Capability.of("inworld-signs", SemVer.of(1, 0, 0)))
                .provide(Capability.of("inworld-containers", SemVer.of(1, 0, 0)))
                .provide(Capability.of("inworld-books", SemVer.of(1, 0, 0)))
                .provide(Capability.of("channel-world", SemVer.of(1, 0, 0)))
                .provide(Capability.of("channel-radius", SemVer.of(1, 0, 0)))
                .provide(Capability.of("click-hover", SemVer.of(1, 0, 0)))
                .build();
    }

    @Override
    public void start(ModuleContext context) throws Exception {
        ChannelRegistry channels = optionalChannels(context);
        InWorldHandler inWorld = new InWorldHandler(channels, context.logger());
        inWorldHandler = inWorld;
        context.services().register(InWorldHandler.class, inWorld);
        context.services().register(InWorldService.class, inWorld);

        copyDefaultConfig(context.configDir());
        SyncBukkitConfig config = SyncBukkitConfig.loadFromConfigDir(context.configDir());
        if (!config.enabled()) {
            context.logger().info("sync-bukkit is disabled by configuration");
            return;
        }

        PlatformHandle handle = context.services().find(PlatformHandle.class)
                .orElseThrow(() -> new IllegalStateException(
                        "sync-bukkit requires the platform handle"));
        Plugin plugin = handle.unwrap(Plugin.class);

        BukkitLocalEnvironment environment = new BukkitLocalEnvironment(plugin);

        BukkitVelocityTransport transport = new BukkitVelocityTransport(plugin);
        BukkitVelocityWorldDirectory directory = new BukkitVelocityWorldDirectory(plugin);
        velocityTransport = transport;
        velocityDirectory = directory;
        context.services().register(VelocityBackendTransport.class, transport);
        context.services().register(VelocityWorldDirectory.class, directory);
        context.resources().onRelease(transport::close);
        context.resources().onRelease(directory::close);

        SyncEventProcessor processor = new SyncEventProcessor(
                required(context, MessageDispatch.class),
                channels,
                required(context, UserLanguageStore.class),
                required(context, PermissionChecker.class),
                context.logger());

        BukkitChatListener created = new BukkitChatListener(
                processor,
                required(context, ActorDirectory.class),
                config,
                context.scheduler(),
                context.logger(),
                environment);
        plugin.getServer().getPluginManager().registerEvents(created, plugin);
        listener = created;
        context.resources().onRelease(() -> {
            created.deactivate();
            HandlerList.unregisterAll(created);
        });

        context.services().register(SyncSink.class,
                new LocalSyncSink("bukkit", context.services(), environment));
        context.logger().info("sync-bukkit listeners and local sink registered");
    }

    @Override
    public void stop() {
        inWorldHandler = null;
        BukkitVelocityTransport transport = velocityTransport;
        velocityTransport = null;
        if (transport != null) {
            transport.close();
        }
        BukkitVelocityWorldDirectory directory = velocityDirectory;
        velocityDirectory = null;
        if (directory != null) {
            directory.close();
        }
        BukkitChatListener current = listener;
        listener = null;
        if (current != null) {
            current.deactivate();
            HandlerList.unregisterAll(current);
        }
    }

    private static <T> T required(ModuleContext context, Class<T> type) {
        return context.services().find(type)
                .orElseThrow(() -> new IllegalStateException(
                        "sync-bukkit requires " + type.getSimpleName()));
    }

    private static ChannelRegistry optionalChannels(ModuleContext context) {
        return context.services().find(ChannelRegistry.class)
                .orElseGet(() -> {
                    context.logger().warn("sync-bukkit: no channel catalog; using the neutral empty registry");
                    return ChannelRegistry.empty();
                });
    }

    private static void copyDefaultConfig(Path configDir) throws IOException {
        Files.createDirectories(configDir);
        Path target = configDir.resolve("config.yml");
        if (Files.exists(target)) {
            return;
        }
        try (InputStream input = SyncBukkitActivator.class.getResourceAsStream("/defaults/config.yml")) {
            if (input == null) {
                return;
            }
            try {
                Files.copy(input, target);
            } catch (FileAlreadyExistsException ignored) {
                // Another activation won the race; keep the existing file.
            }
        }
    }
}
