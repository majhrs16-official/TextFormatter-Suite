package me.majhrs16.suite.velocityhost;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import javax.inject.Inject;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;

import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.api.runtime.PlatformHandle;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.PlaceholderResolver;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.UserLanguageStore;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;
import me.majhrs16.suite.runtime.DefaultConfigInstaller;
import me.majhrs16.suite.runtime.SuiteRuntime;
import me.majhrs16.suite.runtime.YamlUserLanguageStore;

/**
 * Thin Velocity bootstrap of the suite runtime.
 *
 * <p>This is the only artifact importing {@code com.velocitypowered}. It
 * exposes the neutral proxy ports/services and starts {@link SuiteRuntime};
 * it contains no federation protocol, routes, worlds, commands or feature
 * delivery logic. Local chat delivery and permissions are fail-closed on the
 * proxy.</p>
 */
@Plugin(
    id = "textformatter-suite-velocity",
    name = "TextFormatter Suite",
    version = "1.0.0",
    description = "Velocity proxy host adapter for TextFormatter Suite",
    authors = {"majhrs16"}
)
public final class VelocityHostPlugin {

    private final ProxyServer proxy;
    private final Path dataDirectory;
    private final PluginLogger logger = logger();

    private SuiteRuntime runtime;
    private VelocityPlatformPorts ports;
    private VelocityProxyTransportAdapter transport;
    private PlatformPorts.Registration commandRegistration;
    private boolean started;

    @Inject
    public VelocityHostPlugin(ProxyServer proxy, @DataDirectory Path dataDirectory) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory")
            .toAbsolutePath().normalize();
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        start();
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        stop();
    }

    /** Starts the host, platform services and neutral runtime. Idempotent. */
    public synchronized void start() {
        if (started) {
            return;
        }
        try {
            DefaultConfigInstaller.install(dataDirectory, getClass()::getResourceAsStream, logger);
            UserLanguageStore languages = new YamlUserLanguageStore(dataDirectory);
            VelocityActorDirectory directory = new VelocityActorDirectory(proxy, languages);
            String platformVersion = proxy.getVersion() == null ? "unknown"
                : proxy.getVersion().getVersion();
            AtomicReference<SuiteRuntime> runtimeRef = new AtomicReference<>();
            MessageDispatch dispatch = new MessageDispatch() {
                @Override
                public void dispatch(Message message) {
                    SuiteRuntime current = runtimeRef.get();
                    if (current == null) {
                        throw new IllegalStateException("SuiteRuntime is not available yet");
                    }
                    current.messageDispatch().dispatch(message);
                }

                @Override
                public DispatchOutcome dispatchAndReport(Message message) {
                    SuiteRuntime current = runtimeRef.get();
                    if (current == null) {
                        throw new IllegalStateException("SuiteRuntime is not available yet");
                    }
                    return current.messageDispatch().dispatchAndReport(message);
                }
            };
            VelocityPlatformPorts createdPorts = new VelocityPlatformPorts(
                proxy, directory, dispatch, platformVersion, this);
            VelocityProxyTransportAdapter createdTransport =
                new VelocityProxyTransportAdapter(proxy, this);
            SuiteRuntime created = new SuiteRuntime(dataDirectory, createdPorts, logger);
            runtimeRef.set(created);
            created.registerPlatformService(ChatDelivery.class, new VelocityChatDelivery());
            created.registerPlatformService(ActorDirectory.class, directory);
            created.registerPlatformService(PermissionChecker.class,
                (actor, permission) -> false);
            created.registerPlatformService(UserLanguageStore.class, languages);
            created.registerPlatformService(PlaceholderResolver.class,
                new VelocityPlaceholderResolver());
            created.registerPlatformService(PluginLogger.class, logger);
            created.registerPlatformService(PlatformHandle.class,
                (PlatformHandle) () -> proxy);
            created.registerPlatformService(VelocityProxyTransport.class, createdTransport);
            this.runtime = created;
            this.ports = createdPorts;
            this.transport = createdTransport;
            created.start();
            this.commandRegistration = created.registerCommands();
            this.started = true;
        } catch (IOException | RuntimeException failure) {
            cleanupFailedStart();
            throw new IllegalStateException(
                "Cannot start TextFormatter Suite Velocity host: " + failure.getMessage(),
                failure);
        }
    }

    /** Stops commands, runtime and transport listeners. Idempotent. */
    public synchronized void stop() {
        if (!started) {
            return;
        }
        started = false;
        RuntimeException failure = null;
        if (commandRegistration != null) {
            try {
                commandRegistration.close();
            } catch (RuntimeException error) {
                failure = error;
            } finally {
                commandRegistration = null;
            }
        }
        if (runtime != null) {
            try {
                runtime.close();
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            } finally {
                runtime = null;
            }
        }
        if (transport != null) {
            try {
                transport.close();
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            } finally {
                transport = null;
            }
        }
        ports = null;
        if (failure != null) {
            throw failure;
        }
    }

    private void cleanupFailedStart() {
        if (commandRegistration != null) {
            try {
                commandRegistration.close();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup before propagating the start failure.
            }
            commandRegistration = null;
        }
        if (runtime != null) {
            try {
                runtime.close();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup before propagating the start failure.
            }
            runtime = null;
        }
        if (transport != null) {
            try {
                transport.close();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup before propagating the start failure.
            }
            transport = null;
        }
        ports = null;
        started = false;
    }

    /** @return the neutral runtime, or {@code null} while stopped. */
    public synchronized SuiteRuntime runtime() {
        return runtime;
    }

    /** @return the proxy platform ports, or {@code null} while stopped. */
    public synchronized VelocityPlatformPorts ports() {
        return ports;
    }

    /** @return the neutral transport shared with the proxy role package. */
    public synchronized VelocityProxyTransport transport() {
        return transport;
    }

    private static PluginLogger logger() {
        System.Logger log = System.getLogger("TextFormatterSuite");
        return new PluginLogger() {
            @Override public void info(String m, Object... a) {
                log.log(System.Logger.Level.INFO, format(m, a));
            }
            @Override public void warn(String m, Object... a) {
                log.log(System.Logger.Level.WARNING, format(m, a));
            }
            @Override public void error(String m, Object... a) {
                log.log(System.Logger.Level.ERROR, format(m, a));
            }
            @Override public void error(String m, Throwable t) {
                log.log(System.Logger.Level.ERROR, format(m), t);
            }
            @Override public void debug(String m, Object... a) {
                if (Boolean.getBoolean("textformattersuite.debug")) {
                    log.log(System.Logger.Level.DEBUG, "[debug] " + format(m, a));
                }
            }
        };
    }

    private static String format(String message, Object... args) {
        return args == null || args.length == 0 ? message : String.format(message, args);
    }
}
