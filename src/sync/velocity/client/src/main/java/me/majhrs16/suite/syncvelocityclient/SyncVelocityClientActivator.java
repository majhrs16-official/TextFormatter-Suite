package me.majhrs16.suite.syncvelocityclient;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.runtime.ServiceRegistry;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.spi.SyncSink;
import me.majhrs16.suite.api.velocity.VelocityBackendTransport;
import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;
import me.majhrs16.suite.syncvelocity.VelocityClientConfig;
import me.majhrs16.suite.syncvelocity.VelocityClientEngine;
import me.majhrs16.suite.syncvelocity.VelocityConfigException;
import me.majhrs16.suite.syncvelocity.VelocityMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Publishes the neutral {@code velocity} sink service on backend servers.
 *
 * <p>The package never imports platform SDKs: the host backend adapters
 * provide {@link VelocityBackendTransport}, {@link VelocityWorldDirectory} and
 * the pipeline {@link MessageDispatch}. Invalid configuration fails activation
 * explicitly; the sink is started by the sync bus when discovered.</p>
 */
public final class SyncVelocityClientActivator implements ModuleActivator {

    private VelocityClientEngine engine;

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-velocity-client")
            .version(SemVer.of(1, 0, 0))
            .contractVersion(SemVer.of(1, 0, 0))
            .jvmRange(17, 0)
            .provide(Capability.of("sync-sink", SemVer.of(1, 0, 0)))
            .build();
    }

    @Override
    public void start(ModuleContext context) throws Exception {
        installDefaultConfig(context.configDir());
        VelocityClientConfig config;
        try {
            config = VelocityClientConfig.loadFromConfigDir(context.configDir());
        } catch (VelocityConfigException invalid) {
            throw new IllegalStateException(
                "sync-velocity-client configuration is invalid: " + invalid.getMessage(),
                invalid);
        }
        VelocityBackendTransport transport = context.services()
            .find(VelocityBackendTransport.class)
            .orElseThrow(() -> new IllegalStateException(
                "sync-velocity-client requires a VelocityBackendTransport service"));
        VelocityWorldDirectory directory = context.services()
            .find(VelocityWorldDirectory.class)
            .orElseThrow(() -> new IllegalStateException(
                "sync-velocity-client requires a VelocityWorldDirectory service"));
        MessageDispatch dispatch = context.services()
            .find(MessageDispatch.class)
            .orElseThrow(() -> new IllegalStateException(
                "sync-velocity-client requires a MessageDispatch service"));
        Secret secret;
        try {
            secret = config.security().loadSecret(context.configDir());
        } catch (VelocityConfigException invalid) {
            throw new IllegalStateException(
                "sync-velocity-client security is invalid: " + invalid.getMessage(),
                invalid);
        }
        VelocityClientEngine created = null;
        try {
            created = new VelocityClientEngine(transport, directory, dispatch, config,
                secret, System::currentTimeMillis, context.logger(),
                () -> localBackends(context.services()));
            context.services().register(SyncSink.class, created);
            context.services().register(VelocityClientEngine.class, created);
            context.services().register(VelocityMetrics.class, created.metrics());
            context.resources().onRelease(created::close);
            this.engine = created;
            context.logger().info("Velocity backend sink published");
        } catch (RuntimeException failure) {
            if (created != null) {
                created.close();
            } else {
                secret.close();
            }
            throw new IllegalStateException(
                "sync-velocity-client failed to start: " + failure.getClass().getSimpleName(),
                failure);
        }
    }

    @Override
    public void stop() {
        VelocityClientEngine current = engine;
        engine = null;
        if (current != null) {
            current.close();
        }
    }

    private static Set<String> localBackends(ServiceRegistry services) {
        SyncBus bus = services.find(SyncBus.class).orElse(null);
        if (bus == null) {
            return Set.of();
        }
        return bus.sinks().stream()
            .filter(SyncSink::localDelivery)
            .map(SyncSink::name)
            .collect(Collectors.toUnmodifiableSet());
    }

    private static void installDefaultConfig(Path configDir) throws IOException {
        Files.createDirectories(configDir);
        Path target = configDir.resolve("config.yml");
        if (Files.exists(target)) {
            return;
        }
        try (InputStream input = SyncVelocityClientActivator.class
                .getResourceAsStream("/defaults/config.yml")) {
            if (input == null) {
                throw new IOException("bundled sync-velocity-client default config is missing");
            }
            try {
                Files.copy(input, target);
            } catch (FileAlreadyExistsException raced) {
                // Keep the file installed by the concurrent activation.
            }
        }
    }
}
