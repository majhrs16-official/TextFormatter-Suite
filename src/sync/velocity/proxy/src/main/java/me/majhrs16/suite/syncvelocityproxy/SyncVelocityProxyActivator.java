package me.majhrs16.suite.syncvelocityproxy;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;
import me.majhrs16.suite.syncvelocity.VelocityConfigException;
import me.majhrs16.suite.syncvelocity.VelocityMetrics;
import me.majhrs16.suite.syncvelocity.VelocityProxyConfig;
import me.majhrs16.suite.syncvelocity.VelocityProxyEngine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Activates the Velocity proxy federation role on {@code host-velocity}.
 *
 * <p>Invalid configuration or a missing neutral transport fails activation
 * explicitly. The activated engine and secret are released on stop.</p>
 */
public final class SyncVelocityProxyActivator implements ModuleActivator {

    private VelocityProxyEngine engine;

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-velocity-proxy")
            .version(SemVer.of(1, 0, 0))
            .contractVersion(SemVer.of(1, 0, 0))
            .jvmRange(17, 0)
            .provide(Capability.of("velocity-proxy", SemVer.of(1, 0, 0)))
            .build();
    }

    @Override
    public void start(ModuleContext context) throws Exception {
        installDefaultConfig(context.configDir());
        VelocityProxyConfig config;
        try {
            config = VelocityProxyConfig.loadFromConfigDir(context.configDir());
        } catch (VelocityConfigException invalid) {
            throw new IllegalStateException(
                "sync-velocity-proxy configuration is invalid: " + invalid.getMessage(),
                invalid);
        }
        VelocityProxyTransport transport = context.services()
            .find(VelocityProxyTransport.class)
            .orElseThrow(() -> new IllegalStateException(
                "sync-velocity-proxy requires a VelocityProxyTransport service"));
        Secret secret;
        try {
            secret = config.security().loadSecret(context.configDir());
        } catch (VelocityConfigException invalid) {
            throw new IllegalStateException(
                "sync-velocity-proxy security is invalid: " + invalid.getMessage(),
                invalid);
        }
        VelocityProxyEngine created = null;
        try {
            created = new VelocityProxyEngine(transport, config, secret,
                System::currentTimeMillis, context.logger());
            created.start();
            context.services().register(VelocityProxyEngine.class, created);
            context.services().register(VelocityMetrics.class, created.metrics());
            context.resources().onRelease(created::close);
            this.engine = created;
            context.logger().info("Velocity proxy federation role active");
        } catch (RuntimeException failure) {
            if (created != null) {
                created.close();
            } else {
                secret.close();
            }
            throw new IllegalStateException(
                "sync-velocity-proxy failed to start: " + failure.getClass().getSimpleName(),
                failure);
        }
    }

    @Override
    public void stop() {
        VelocityProxyEngine current = engine;
        engine = null;
        if (current != null) {
            current.close();
        }
    }

    private static void installDefaultConfig(Path configDir) throws IOException {
        Files.createDirectories(configDir);
        Path target = configDir.resolve("config.yml");
        if (Files.exists(target)) {
            return;
        }
        try (InputStream input = SyncVelocityProxyActivator.class
                .getResourceAsStream("/defaults/config.yml")) {
            if (input == null) {
                throw new IOException("bundled sync-velocity-proxy default config is missing");
            }
            try {
                Files.copy(input, target);
            } catch (FileAlreadyExistsException raced) {
                // Keep the file installed by the concurrent activation.
            }
        }
    }
}
