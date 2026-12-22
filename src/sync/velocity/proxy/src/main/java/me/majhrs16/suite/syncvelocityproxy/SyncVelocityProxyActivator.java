package me.majhrs16.suite.syncvelocityproxy;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageService;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;
import me.majhrs16.suite.syncvelocity.VelocityConfigException;
import me.majhrs16.suite.syncvelocity.VelocityMetrics;
import me.majhrs16.suite.syncvelocity.VelocityProxyConfig;
import me.majhrs16.suite.syncvelocity.VelocityProxyEngine;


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
        ConfigStorage storage = context.services().find(StorageService.class)
            .orElseThrow(() -> new IllegalStateException(
                "sync-velocity-proxy requires the storage service"))
            .module("sync-velocity-proxy");
        if (!storage.exists("config")) {
            storage.write("config", VelocityProxyConfig.defaultDocument());
        }
        VelocityProxyConfig config;
        try {
            config = VelocityProxyConfig.load(storage);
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
}
