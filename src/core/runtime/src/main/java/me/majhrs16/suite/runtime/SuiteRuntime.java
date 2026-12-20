package me.majhrs16.suite.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.command.CommandRegistry;
import me.majhrs16.suite.api.command.CommandRoot;
import me.majhrs16.suite.api.config.ConfigRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.pipeline.PipelinePlan;
import me.majhrs16.suite.api.pipeline.PipelineServices;
import me.majhrs16.suite.api.pipeline.PipelineSettings;
import me.majhrs16.suite.api.pipeline.PipelineStage;
import me.majhrs16.suite.api.spi.LocalDelivery;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.pipeline.PipelineTrace;
import me.majhrs16.suite.api.runtime.ModuleState;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.runtime.ServiceRegistry;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.PipelineTraceSource;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.TranslationService;
import me.majhrs16.suite.api.sync.ActionAudit;
import me.majhrs16.suite.api.sync.ProgramGrantStore;
import me.majhrs16.suite.host.DeliveryExecutor;
import me.majhrs16.suite.host.PipelineEngine;
import me.majhrs16.suite.host.PipelineEnvironment;
import me.majhrs16.suite.host.PipelineOutcome;
import me.majhrs16.suite.host.RecipientResolver;
import me.majhrs16.suite.host.ResolvedStage;
import me.majhrs16.suite.host.SkippedStage;
import me.majhrs16.suite.host.config.ConfigLoader;
import me.majhrs16.suite.host.config.HostConfig;
import me.majhrs16.suite.host.config.HostPaths;
import me.majhrs16.suite.host.debug.DebugEndpoint;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.manager.spi.InstallResult;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.PackageManager;
import me.majhrs16.suite.manager.spi.PackageOperationException;
import me.majhrs16.suite.manager.spi.RemoveResult;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;

/**
 * Neutral composition root of the suite.
 *
 * <p>Owns the package manager, the module host and the package-to-runtime
 * bridge. Adapters construct it with their data directory and a
 * {@link PlatformPorts} implementation, then call {@link #start()}. No feature
 * type appears here: features are packages activated through
 * {@link ModuleHost}.</p>
 *
 * <p>Layout derived from the adapter data directory:</p>
 * <pre>
 *   &lt;data&gt;/manager/library/packages   installed module JARs
 *   &lt;data&gt;/manager/library/status     installation database
 *   &lt;data&gt;/config/&lt;module&gt;     module configuration
 *   &lt;data&gt;/manager/runtime            transient runtime state
 * </pre>
 */
public final class SuiteRuntime implements AutoCloseable {

    private static final String DEBUG_ENDPOINT_ENABLED =
            "textformattersuite.debug.endpoint.enabled";
    private static final String DEBUG_ENDPOINT_PORT =
            "textformattersuite.debug.endpoint.port";
    private static final String DEBUG_ENDPOINT_TOKEN =
            "textformattersuite.debug.endpoint.token";
    private static final String DEBUG_ENDPOINT_TOKEN_ENV =
            "TEXTFORMATTERSUITE_DEBUG_TOKEN";

    private final Path dataDir;
    private final Path managerDir;
    private final Path libraryRoot;
    private final Path configRoot;
    private final Path runtimeDir;
    private final PlatformPorts ports;
    private final PluginLogger logger;

    private PackageManager manager;
    private ManagerBootstrap.Loaded loadedManager;
    private ModuleHost moduleHost;
    private PackageRuntime packageRuntime;
    private RuntimeStateStore stateStore;
    private RuntimeCommandRegistry commands;
    private RuntimeConfigRegistry configs;
    private StorageService storage;
    private PlatformPorts.Registration commandRegistration;
    private boolean commandRootRestartRequired;
    private final Map<Class<?>, Object> pendingPlatformServices = new LinkedHashMap<>();
    private final List<ServiceRegistry.Registration> platformRegistrations =
        new ArrayList<>();
    private final RuntimeMessageDispatch messageDispatch = new RuntimeMessageDispatch();
    private PipelineEngine pipeline;
    private DeliveryExecutor deliveryExecutor;
    private ServiceRegistry.Registration deliveryRegistration;
    private DebugEndpoint debugEndpoint;
    private HostConfig config;
    private ProgramGrantConfigStore programGrants;
    private AppendOnlyActionAudit actionAudit;
    private long pipelinePlanVersion;
    private String pipelineError = "pipeline has not been built";
    private boolean started;

    /**
     * @param dataDir adapter data directory (plugin data folder / mod config
     *                directory)
     * @param ports   platform ports implemented by the adapter
     * @param logger  runtime logger
     */
    public SuiteRuntime(Path dataDir, PlatformPorts ports, PluginLogger logger) {
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir").toAbsolutePath().normalize();
        this.managerDir = this.dataDir.resolve("manager");
        this.libraryRoot = managerDir.resolve("library");
        this.configRoot = HostPaths.moduleConfigRoot(this.dataDir);
        this.runtimeDir = managerDir.resolve("runtime");
        this.ports = Objects.requireNonNull(ports, "ports");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Registers an adapter-provided platform service before modules activate.
     *
     * <p>Packages resolve these ports from the shared {@link ServiceRegistry}
     * during activation. Registration after {@link #start()} is rejected
     * because modules have already run their {@code start()} hooks.</p>
     *
     * @param type    service contract
     * @param service adapter implementation
     * @param <T>     service type
     */
    public synchronized <T> void registerPlatformService(Class<T> type, T service) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(service, "service");
        if (started) {
            throw new IllegalStateException(
                "register platform services before start()");
        }
        pendingPlatformServices.put(type, service);
    }

    /**
     * Initializes the package manager, creates the module host and activates
     * every package recorded in {@code library/status}. Files without a status
     * entry are not executable: the status database is the authoritative
     * installation pointer.
     *
     * @throws IOException if the manager cannot be initialized
     */
    public synchronized void start() throws IOException {
        if (started) {
            return;
        }
        DebugSettings debugSettings = loadDebugSettings();

        loadedManager = ManagerBootstrap.load(
                managerDir,
                logger,
                ports.info().name(),
                ports.info().arch(),
                ports.info().os(),
                ports.info().javaMajor());
        manager = loadedManager.manager();
        try {
            manager.initialize();
        } catch (IOException | RuntimeException failure) {
            try {
                loadedManager.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            loadedManager = null;
            manager = null;
            throw failure;
        }

        stateStore = new RuntimeStateStore(runtimeDir, logger);
        ConfigLoader.LoadResult<CommandRoot> commandRoot =
                CommandRootConfig.load(dataDir, logger);
        for (String error : commandRoot.errors()) {
            logger.error("Command root config error: " + error);
        }
        commands = new RuntimeCommandRegistry(commandRoot.config(), logger);
        commandRootRestartRequired = false;
        configs = new RuntimeConfigRegistry();
        moduleHost = new ModuleHost(
                libraryRoot, configRoot, ports.info(), logger, stateStore, commands, configs);
        storage = StorageBootstrap.open(dataDir, logger);
        platformRegistrations.add(moduleHost.services().register(
                StorageService.class, storage));
        platformRegistrations.add(moduleHost.services().register(
            MessageDispatch.class, messageDispatch));
        Path iflowConfig = HostPaths.moduleConfigDir(dataDir, "iflow");
        programGrants = ProgramGrantConfigStore.load(
                storage.module("iflow"), logger);
        actionAudit = new AppendOnlyActionAudit(
                iflowConfig.resolve("audit.log"), logger);
        platformRegistrations.add(moduleHost.services().register(
            ProgramGrantStore.class, programGrants));
        platformRegistrations.add(moduleHost.services().register(
            ActionAudit.class, actionAudit));
        registerPendingPlatformServices();
        packageRuntime = new PackageRuntime(manager, moduleHost, logger);
        SuiteCommands.register(commands, this);

        List<PackageEntry> installed = manager.packageList();
        List<ActivationResult> results = packageRuntime.activate(installed);
        for (ActivationResult result : results) {
            if (!result.isSuccess()) {
                logger.warn("Module " + result.moduleId() + " was not activated at startup: "
                        + result.message());
            }
        }
        started = true;
        try {
            rebuildPipeline();
            startDebugEndpoint(debugSettings);
        } catch (IOException | RuntimeException failure) {
            stop();
            throw failure;
        }
    }

    private DebugSettings loadDebugSettings() {
        if (!Boolean.getBoolean(DEBUG_ENDPOINT_ENABLED)) {
            return null;
        }
        String token = System.getenv(DEBUG_ENDPOINT_TOKEN_ENV);
        if (token == null || token.isBlank()) {
            token = System.getProperty(DEBUG_ENDPOINT_TOKEN);
        }
        if (token == null || token.isBlank()) {
            throw new IllegalStateException(
                "Debug endpoint enabled without token: set " + DEBUG_ENDPOINT_TOKEN_ENV
                    + " or -D" + DEBUG_ENDPOINT_TOKEN);
        }
        String rawPort = System.getProperty(DEBUG_ENDPOINT_PORT, "9091").trim();
        int port;
        try {
            port = Integer.parseInt(rawPort);
        } catch (NumberFormatException failure) {
            throw new IllegalStateException(
                "Invalid debug endpoint port '" + rawPort + "' in -D"
                    + DEBUG_ENDPOINT_PORT, failure);
        }
        if (port < 0 || port > 65535) {
            throw new IllegalStateException(
                "Debug endpoint port out of range 0..65535: " + port);
        }
        return new DebugSettings(port, token);
    }

    private void startDebugEndpoint(DebugSettings settings) throws IOException {
        if (settings == null) {
            return;
        }
        DebugEndpoint endpoint = new DebugEndpoint(
            messageDispatch,
            () -> {
                ModuleHost host = moduleHost;
                return host == null
                    ? null
                    : host.services().find(ChannelRegistry.class).orElse(null);
            },
            logger,
            settings.token(),
            settings.port());
        try {
            endpoint.start();
        } catch (RuntimeException failure) {
            endpoint.stop();
            throw failure;
        }
        debugEndpoint = endpoint;
    }

    private record DebugSettings(int port, String token) {
    }

    private void registerPendingPlatformServices() {
        for (Map.Entry<Class<?>, Object> entry : pendingPlatformServices.entrySet()) {
            platformRegistrations.add(registerTyped(
                entry.getKey(), entry.getValue()));
        }
    }

    private <T> ServiceRegistry.Registration registerTyped(Class<T> type, Object service) {
        return moduleHost.services().register(type, type.cast(service));
    }

    /**
     * Builds the message pipeline from the services published by active
     * packages and the ports supplied by the adapter.
     *
     * <p>If a required package is not active the pipeline is left explicitly
     * unavailable; {@link #messageDispatch()} fails with the missing service
     * list instead of silently dropping messages. Installing or removing
     * packages rebuilds the pipeline.</p>
     */
    private synchronized void rebuildPipeline() {
        closePipeline();
        long planVersion = ++pipelinePlanVersion;
        ConfigLoader.LoadResult<HostConfig> configResult =
                ConfigLoader.loadConfig(dataDir, logger);
        if (!configResult.isValid()) {
            for (String error : configResult.errors()) {
                logger.error("Config error: " + error);
            }
            // A missing file is the documented first-install case and uses the
            // installer defaults. An existing invalid file must not be papered
            // over with a fallback pipeline.
            if (Files.exists(HostPaths.suiteConfig(dataDir))) {
                failPipeline("invalid config: " + String.join("; ", configResult.errors()));
                return;
            }
        }
        HostConfig loaded = configResult.config();
        config = loaded;

        try {
            ActorDirectory actors = requireService(ActorDirectory.class);
            PermissionChecker permissions = requireService(PermissionChecker.class);
            ChatDelivery delivery = requireService(ChatDelivery.class);
            Optional<ChannelRegistry> channels = moduleHost.services().find(ChannelRegistry.class);
            Optional<TranslationService> translation =
                    moduleHost.services().find(TranslationService.class);

            PipelinePlan plan = PipelinePlan.of(loaded.pipeline(), planVersion);
            ResolvedStages stages = resolveStages(plan);

            PipelineEnvironment environment = new PipelineEnvironment(
                    actors,
                    permissions,
                    channels,
                    translation,
                    new PipelineSettings(loaded.defaultLanguage(),
                            loaded.engineParallel(), loaded.soundEnabled()),
                    new RegistryServices(moduleHost.services()),
                    loaded.outputs(),
                    logger,
                    loaded.engineParallel());
            RecipientResolver recipients = new RecipientResolver(actors, permissions, logger);
            DeliveryExecutor executor = new DeliveryExecutor(
                    delivery, channels.orElse(null), loaded.soundEnabled(), logger);
            deliveryExecutor = executor;
            deliveryRegistration = moduleHost.services().register(
                    LocalDelivery.class, executor);
            PipelineEngine built = new PipelineEngine(
                    plan, stages.resolved(), stages.skipped(), recipients,
                    environment, planVersion);

            pipeline = built;
            messageDispatch.bind(built);
            pipelineError = null;
            logger.info("Message pipeline ready (v" + planVersion + "): "
                    + stages.resolved().size() + " stage(s), "
                    + stages.skipped().size() + " skipped");
        } catch (RuntimeException failure) {
            releaseDelivery();
            failPipeline(failure.getMessage() == null
                    ? failure.getClass().getSimpleName()
                    : failure.getMessage());
        }
    }

    private void releaseDelivery() {
        if (deliveryRegistration != null) {
            deliveryRegistration.close();
            deliveryRegistration = null;
        }
        if (deliveryExecutor != null) {
            deliveryExecutor.close();
            deliveryExecutor = null;
        }
    }

    private void failPipeline(String reason) {
        pipelineError = reason;
        messageDispatch.fail(reason);
        logger.warn("Message pipeline unavailable: " + reason);
    }

    /**
     * Maps the plan's stage ids to the services published by active modules.
     *
     * <p>Base ids are always known contracts: a plan that lists them is valid
     * even when no feature is installed, and missing ones become {@code SKIPPED}.
     * A non-base id that no installed descriptor declares is an invalid plan.</p>
     */
    private ResolvedStages resolveStages(PipelinePlan plan) {
        Map<String, PipelineStage> published = new LinkedHashMap<>();
        for (PipelineStage stage : moduleHost.services().findAll(PipelineStage.class)) {
            if (published.putIfAbsent(stage.id(), stage) != null) {
                throw new IllegalArgumentException("duplicate stage id: " + stage.id());
            }
        }

        Set<String> known = new LinkedHashSet<>(HostConfig.BASE_PIPELINE);
        for (ModuleDescriptor descriptor : moduleHost.knownDescriptors().values()) {
            for (Capability capability : descriptor.provides()) {
                String name = capability.name();
                if (name.startsWith("stage:")) {
                    known.add(name.substring("stage:".length()));
                }
            }
        }

        List<ResolvedStage> resolved = new ArrayList<>();
        List<SkippedStage> skipped = new ArrayList<>();
        for (String stageId : plan.stageIds()) {
            PipelineStage stage = published.get(stageId);
            if (stage != null) {
                String owner = moduleHost.services()
                        .ownerOf(PipelineStage.class, stage)
                        .orElse("unknown");
                resolved.add(new ResolvedStage(stageId, owner, stage));
            } else if (known.contains(stageId)) {
                skipped.add(new SkippedStage(stageId, "module-inactive"));
            } else {
                throw new IllegalArgumentException(
                        "stage '" + stageId + "' is not declared by any installed module");
            }
        }
        return new ResolvedStages(resolved, skipped);
    }

    private record ResolvedStages(List<ResolvedStage> resolved, List<SkippedStage> skipped) {
    }

    private record RegistryServices(ServiceRegistry registry) implements PipelineServices {
        @Override
        public <T> Optional<T> find(Class<T> type) {
            return registry.find(type);
        }

        @Override
        public <T> List<T> findAll(Class<T> type) {
            return registry.findAll(type);
        }
    }

    private <T> T requireService(Class<T> type) {
        return moduleHost.services().find(type).orElseThrow(() ->
                new IllegalStateException("missing service " + type.getName()));
    }

    private synchronized void closePipeline() {
        messageDispatch.unbind();
        if (pipeline != null) {
            pipeline.close();
            pipeline = null;
        }
        releaseDelivery();
    }

    /**
     * Deactivates every active module and releases runtime resources. Safe to
     * call more than once.
     */
    public synchronized void stop() {
        if (debugEndpoint != null) {
            debugEndpoint.stop();
            debugEndpoint = null;
        }
        closePipeline();
        if (commandRegistration != null) {
            commandRegistration.close();
            commandRegistration = null;
        }
        for (ServiceRegistry.Registration registration : platformRegistrations) {
            registration.close();
        }
        platformRegistrations.clear();
        if (actionAudit != null) {
            actionAudit.close();
            actionAudit = null;
        }
        programGrants = null;
        if (moduleHost != null) {
            moduleHost.close();
        }
        moduleHost = null;
        if (storage != null) {
            storage.close();
            storage = null;
        }
        packageRuntime = null;
        stateStore = null;
        commands = null;
        configs = null;
        manager = null;
        if (loadedManager != null) {
            try {
                loadedManager.close();
            } catch (IOException closeFailure) {
                logger.warn("Cannot close manager class loader: " + closeFailure.getMessage());
            }
            loadedManager = null;
        }
        commandRootRestartRequired = false;
        started = false;
    }

    @Override
    public void close() {
        stop();
    }

    /**
     * Registers the neutral {@code suite} command through the platform ports.
     *
     * @return registration handle
     */
    public synchronized PlatformPorts.Registration registerCommands() {
        ensureStarted();
        if (commandRootRestartRequired) {
            throw new IllegalStateException(
                    "command root requires a server restart before it can be registered");
        }
        if (commandRegistration == null) {
            commandRegistration = registerRootCommand();
        }
        return commandRegistration;
    }

    private PlatformPorts.Registration registerRootCommand() {
        PlatformPorts.Registration delegate =
                ports.registerCommand(new RootCommand(commands, ports));
        return new PlatformPorts.Registration() {
            @Override
            public void close() {
                try {
                    delegate.close();
                } finally {
                    synchronized (SuiteRuntime.this) {
                        if (commandRegistration == this) {
                            commandRegistration = null;
                        }
                    }
                }
            }
        };
    }

    /**
     * Reloads {@code commands.yml} and re-registers the platform root command
     * when the configured root or its aliases changed.
     *
     * <p>Module command registrations are root-relative and are not touched.
     * If the platform cannot release the old root, the runtime reports
     * {@link CommandRootChange.Status#RESTART_REQUIRED} instead of pretending
     * that the change was applied.</p>
     *
     * @return outcome and the root that remains active
     */
    public synchronized CommandRootChange reloadCommandRoot() {
        ensureStarted();
        if (commandRootRestartRequired) {
            return new CommandRootChange(
                    CommandRootChange.Status.RESTART_REQUIRED,
                    "La raíz de comandos requiere reiniciar el servidor antes de "
                            + "volver a intentar el re-registro.",
                    commands.root());
        }
        ConfigLoader.LoadResult<CommandRoot> loaded =
                CommandRootConfig.load(dataDir, logger);
        if (!loaded.isValid()) {
            String detail = String.join("; ", loaded.errors());
            logger.error("Command root reload rejected: " + detail);
            return new CommandRootChange(
                    CommandRootChange.Status.FAILED,
                    "No se cambió la raíz de comandos: " + detail,
                    commands.root());
        }

        CommandRoot next = loaded.config();
        CommandRoot previous = commands.root();
        if (next.equals(previous)) {
            commandRootRestartRequired = false;
            return new CommandRootChange(
                    CommandRootChange.Status.UNCHANGED,
                    "La raíz de comandos ya es /" + next.display() + ".",
                    previous);
        }

        if (commandRegistration == null) {
            commands.setRoot(next);
            commandRootRestartRequired = false;
            return new CommandRootChange(
                    CommandRootChange.Status.APPLIED,
                    "Raíz de comandos aplicada: /" + next.display() + ".",
                    next);
        }

        PlatformPorts.Registration old = commandRegistration;
        try {
            old.close();
        } catch (RuntimeException failure) {
            commandRootRestartRequired = true;
            logger.error("Cannot unregister command root /" + previous.display(), failure);
            return new CommandRootChange(
                    CommandRootChange.Status.RESTART_REQUIRED,
                    "No se pudo retirar la raíz /" + previous.display()
                            + "; reinicia el servidor para aplicar /"
                            + next.display() + ".",
                    previous);
        }

        commands.setRoot(next);
        try {
            commandRegistration = registerRootCommand();
            commandRootRestartRequired = false;
            return new CommandRootChange(
                    CommandRootChange.Status.APPLIED,
                    "Raíz de comandos aplicada: /" + next.display() + ".",
                    next);
        } catch (RuntimeException failure) {
            commands.setRoot(previous);
            try {
                commandRegistration = registerRootCommand();
                commandRootRestartRequired = false;
                logger.error("Cannot register command root /" + next.display()
                        + "; restored /" + previous.display(), failure);
                return new CommandRootChange(
                        CommandRootChange.Status.FAILED,
                        "No se pudo registrar /" + next.display()
                                + "; se restauró /" + previous.display() + ".",
                        previous);
            } catch (RuntimeException restoreFailure) {
                commandRootRestartRequired = true;
                logger.error("Cannot restore command root /" + previous.display(),
                        restoreFailure);
                return new CommandRootChange(
                        CommandRootChange.Status.RESTART_REQUIRED,
                        "No se pudo registrar /" + next.display()
                                + " ni restaurar /" + previous.display()
                                + "; reinicia el servidor.",
                        previous);
            }
        }
    }

    /**
     * @return {@code true} when a failed hot reload left the platform command
     *         tree in a state that only a server restart can repair
     */
    public synchronized boolean commandRootRestartRequired() {
        return commandRootRestartRequired;
    }

    /**
     * Restarts every active module from its installed JAR and rebuilds the
     * message pipeline.
     *
     * <p>The pipeline is closed before the modules restart so no dispatch uses
     * a service from a classloader that is being released. Preset application
     * uses this method after persisting the new files.</p>
     *
     * @return one activation result per restarted module
     */
    public synchronized List<ActivationResult> reloadActiveModules() {
        ensureStarted();
        if (programGrants != null) {
            programGrants.reload();
        }
        closePipeline();
        List<ActivationResult> results = moduleHost.reloadActiveModules();
        rebuildPipeline();
        return results;
    }

    /**
     * Installs a local distribution ZIP and activates or hot-upgrades its
     * modules.
     *
     * @param zipPath distribution ZIP
     * @param force   force conflicting packages
     * @return one change per activated or upgraded module
     * @throws PackageOperationException if installation fails
     */
    public List<PackageChange> installLocal(Path zipPath, boolean force)
            throws PackageOperationException {
        ensureStarted();
        List<PackageChange> result = packageRuntime.installLocal(zipPath, force);
        rebuildPipeline();
        return result;
    }

    /**
     * Installs packages from configured repositories and activates the new
     * modules.
     *
     * @param packages package names
     * @param version  version constraint
     * @param channel  release channel
     * @param force    force conflicting packages
     * @return manager result
     */
    public InstallResult installFromRepositories(List<String> packages,
                                                              String version,
                                                              String channel,
                                                              boolean force) {
        ensureStarted();
        InstallResult result =
                packageRuntime.installFromRepositories(packages, version, channel, force);
        rebuildPipeline();
        return result;
    }

    /**
     * Upgrades every installed package.
     *
     * @return manager result
     */
    public InstallResult upgrade() {
        ensureStarted();
        InstallResult result = packageRuntime.upgrade();
        rebuildPipeline();
        return result;
    }

    /**
     * Cleans only the stage-1 download cache. Installed files, status, journal
     * and trash are untouched.
     *
     * @throws IOException if the cache cannot be cleaned
     */
    public void cacheClean() throws IOException {
        ensureStarted();
        manager.cacheClean();
    }

    /**
     * Deactivates and removes an installed package.
     *
     * @param name       package name
     * @param version    exact version or {@code any}
     * @param channel    release channel
     * @param autoRemove also remove unused dependencies
     * @throws PackageOperationException if removal fails
     */
    public void removeLocal(String name, String version, String channel, boolean autoRemove)
            throws PackageOperationException {
        ensureStarted();
        packageRuntime.removeLocal(name, version, channel, autoRemove);
        rebuildPipeline();
    }

    /**
     * Deactivates and removes a package through the repository manager.
     *
     * @param name       package name
     * @param version    exact version or {@code any}
     * @param channel    release channel
     * @param autoRemove also remove unused dependencies
     * @return manager result
     */
    public RemoveResult removeFromRepositories(String name, String version,
                                                            String channel, boolean autoRemove) {
        ensureStarted();
        RemoveResult result =
                packageRuntime.removeFromRepositories(name, version, channel, autoRemove);
        rebuildPipeline();
        return result;
    }

    /** @return runtime state per known module. */
    public Map<String, ModuleState> snapshot() {
        ensureStarted();
        return moduleHost.snapshot();
    }

    /** @return ids of currently active modules. */
    public List<String> activeModules() {
        ensureStarted();
        return moduleHost.activeModules();
    }

    /** @return live service registry shared by active modules. */
    public ServiceRegistry services() {
        ensureStarted();
        return moduleHost.services();
    }

    /**
     * @return the neutral dispatch entry point; calls fail explicitly while the
     *         pipeline is unavailable
     */
    public MessageDispatch messageDispatch() {
        ensureStarted();
        return messageDispatch;
    }

    /** @return the bounded trace buffer fed by every dispatch. */
    public PipelineTraceSource pipelineTraces() {
        ensureStarted();
        return messageDispatch.traces;
    }

    /** @return the default language configured for the runtime. */
    public me.majhrs16.suite.api.message.Language defaultLanguage() {
        ensureStarted();
        return config != null
                ? config.defaultLanguage()
                : HostConfig.defaults().defaultLanguage();
    }

    /** @return {@code true} when the runtime built a pipeline engine. */
    public boolean pipelineAvailable() {
        ensureStarted();
        return pipeline != null;
    }

    /** @return why the pipeline is unavailable, or {@code null} when ready. */
    public String pipelineError() {
        ensureStarted();
        return pipelineError;
    }

    /** @return the runtime-wide command registry. */
    public CommandRegistry commands() {
        ensureStarted();
        return commands;
    }

    /** @return the runtime-wide configuration registry. */
    public ConfigRegistry configs() {
        ensureStarted();
        return configs;
    }

    /** @return event bus shared by active modules. */
    public RuntimeEventBus events() {
        ensureStarted();
        return moduleHost.events();
    }

    /** @return package manager, for command-level package queries. */
    public PackageManager manager() {
        ensureStarted();
        return manager;
    }

    /** @return {@code "installed"} or {@code "seed"} depending on ADR-042 resolution. */
    public synchronized String managerSource() {
        return loadedManager == null ? "unloaded" : loadedManager.source();
    }

    /** @return module host, for advanced runtime operations. */
    public ModuleHost modules() {
        ensureStarted();
        return moduleHost;
    }

    /** @return package/runtime bridge. */
    public PackageRuntime packages() {
        ensureStarted();
        return packageRuntime;
    }

    /** @return the platform ports supplied by the adapter. */
    public PlatformPorts platform() {
        return ports;
    }

    public Path dataDir() { return dataDir; }
    public Path managerDir() { return managerDir; }
    public Path libraryRoot() { return libraryRoot; }
    public Path configRoot() { return configRoot; }
    public Path runtimeDir() { return runtimeDir; }

    /** @return {@code true} after a successful {@link #start()}. */
    public boolean isStarted() {
        return started;
    }

    private void ensureStarted() {
        if (!started) {
            throw new IllegalStateException("SuiteRuntime is not started");
        }
    }

    /**
     * Stable {@link MessageDispatch} handle published before packages activate.
     * It is rebound after every pipeline rebuild, so packages keep the same
     * service reference across hot installs and unloads.
     */
    private static final class RuntimeMessageDispatch implements MessageDispatch {

        private final RuntimeTraceBuffer traces = new RuntimeTraceBuffer();
        private volatile PipelineEngine engine;
        private volatile String error = "pipeline has not been built";

        private void bind(PipelineEngine next) {
            engine = next;
            error = null;
        }

        private void unbind() {
            engine = null;
            error = "pipeline is being rebuilt";
        }

        private void fail(String reason) {
            engine = null;
            error = reason;
        }

        private PipelineEngine require() {
            PipelineEngine current = engine;
            if (current == null) {
                throw new IllegalStateException("Message pipeline unavailable: " + error);
            }
            return current;
        }

        private PipelineOutcome run(me.majhrs16.suite.api.message.Message message) {
            PipelineOutcome outcome = require().dispatch(message);
            traces.record(message.id().toString(), outcome.trace());
            return outcome;
        }

        @Override
        public void dispatch(me.majhrs16.suite.api.message.Message message) {
            run(message);
        }

        @Override
        public DispatchOutcome dispatchAndReport(me.majhrs16.suite.api.message.Message message) {
            PipelineOutcome outcome = run(message);
            return new DispatchOutcome(
                    outcome.status(), outcome.considered(), outcome.delivered(),
                    outcome.silenced(), outcome.redirected(), outcome.failed(),
                    outcome.queued(), outcome.discarded(), outcome.outputs());
        }
    }

    /**
     * Bounded ring of dispatch traces keyed by message id.
     *
     * <p>The id map keeps the most recent trace per message; evicting an older
     * entry never removes a newer trace for the same id.</p>
     */
    private static final class RuntimeTraceBuffer implements PipelineTraceSource {

        private static final int CAPACITY = 256;

        private final Deque<Entry> entries = new ArrayDeque<>(CAPACITY);
        private final Map<String, PipelineTrace> byMessageId = new HashMap<>();

        private synchronized void record(String messageId, PipelineTrace trace) {
            Entry entry = new Entry(messageId, trace);
            entries.addLast(entry);
            byMessageId.put(messageId, trace);
            while (entries.size() > CAPACITY) {
                Entry evicted = entries.removeFirst();
                if (byMessageId.get(evicted.messageId()) == evicted.trace()) {
                    byMessageId.remove(evicted.messageId());
                }
            }
        }

        @Override
        public synchronized PipelineTrace lastTrace(String messageId) {
            return byMessageId.get(messageId);
        }

        @Override
        public synchronized List<PipelineTrace> recentTraces() {
            return entries.stream().map(Entry::trace).toList();
        }
    }

    private record Entry(String messageId, PipelineTrace trace) {
    }
}
