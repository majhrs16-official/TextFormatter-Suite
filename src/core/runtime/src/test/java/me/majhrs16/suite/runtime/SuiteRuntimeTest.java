package me.majhrs16.suite.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.message.SoundSpec;
import me.majhrs16.suite.api.pipeline.DeliveryEnvelope;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.runtime.ModuleState;
import me.majhrs16.suite.api.runtime.PlatformInfo;
import me.majhrs16.suite.api.runtime.PlatformPorts;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.LocalDelivery;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.SuiteLogger;
import me.majhrs16.suite.api.spi.PresetService;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.manager.apt.ManagerFacade;
import me.majhrs16.suite.storage.StorageException;
import me.majhrs16.suite.storage.StorageFormat;
import me.majhrs16.suite.storage.StorageService;

import net.kyori.adventure.text.Component;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * F4a gate: the neutral composition root starts, activates installed modules,
 * installs/removes packages and exposes a command without importing features.
 */
class SuiteRuntimeTest {

    @TempDir
    Path tempDir;

    private final SuiteLogger logger = FixtureModules.logger();
    private final FakePorts ports = new FakePorts();

    @Test
    void startsWithPreinstalledModulesAndStopDeactivatesThem() throws Exception {
        Path jar = FixtureModules.buildJar(tempDir, "pre", "1.0.0", "pre",
                null, null, false, false);
        Path zip = FixtureModules.buildPackageZip(
                tempDir, "pre", "1.0.0", "stable", jar, null);
        Path data = tempDir.resolve("data");
        ManagerFacade manager = new ManagerFacade(data.resolve("manager"), logger,
                ports.info().name(), ports.info().arch(), ports.info().os(),
                ports.info().javaMajor());
        manager.initialize();
        manager.packageInstall(zip, false);

        try (SuiteRuntime runtime = new SuiteRuntime(data, ports, logger)) {
            runtime.start();

            assertTrue(runtime.isStarted());
            assertEquals(tempDir.resolve("data/config"), runtime.configRoot());
            assertEquals(List.of("pre"), runtime.activeModules());
            assertEquals(ModuleState.ACTIVE, runtime.snapshot().get("pre"));

            runtime.stop();
            runtime.stop();
            assertFalse(runtime.isStarted());
            assertTrue(Files.exists(tempDir.resolve("data/config/pre/released.marker")),
                    "stopping the runtime must deactivate installed modules");

            runtime.start();
            assertEquals(List.of("pre"), runtime.activeModules(),
                    "a stopped runtime can be started again");
        }

        assertTrue(Files.exists(tempDir.resolve("data/config/pre/released.marker")),
                "closing the runtime must deactivate installed modules");
    }

    @Test
    void installsActivatesAndRemovesThroughTheRuntime() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();

            Path jar = FixtureModules.buildJar(tempDir, "demo", "1.0.0", "demo",
                    null, null, false, false);
            Path zip = FixtureModules.buildPackageZip(
                    tempDir, "demo", "1.0.0", "stable", jar, null);

            List<PackageChange> activation = runtime.installLocal(zip, false);

            assertEquals(1, activation.size());
            assertTrue(activation.get(0).isSuccess());
            assertEquals(List.of("demo"), runtime.activeModules());
            assertEquals(1, runtime.manager().packageList().size());

            runtime.removeLocal("demo", "1.0.0", "stable", false);

            assertTrue(runtime.activeModules().isEmpty());
            assertTrue(runtime.manager().packageList().isEmpty());
        }
    }

    @Test
    void commandListsStatesInstallsAndRemoves() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            PlatformPorts.Registration registration = runtime.registerCommands();
            PlatformPorts.Command command = ports.commands.get("suite");
            assertNull(command.permission());
            assertEquals(List.of("txf"), command.aliases());

            Path jar = FixtureModules.buildJar(tempDir, "demo", "1.0.0", "demo",
                    null, null, false, false);
            Path zip = FixtureModules.buildPackageZip(
                    tempDir, "demo", "1.0.0", "stable", jar, null);
            Actor console = Actor.unknown("console");

            command.execute(console, List.of("install", zip.toString()));
            assertTrue(ports.sent.stream().anyMatch(line -> line.contains("Activado: demo")));

            command.execute(console, List.of("list"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.contains("demo 1.0.0")));

            command.execute(console, List.of("state"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.contains("demo: ACTIVE")));

            command.execute(console, List.of("remove", "demo"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.contains("Eliminado: demo")));

            registration.close();
            assertFalse(ports.commands.containsKey("suite"));
        }
    }

    @Test
    void presetsCommandListsAndAppliesThroughTheNeutralService() throws Exception {
        List<Path> appliedRoots = new ArrayList<>();
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.registerPlatformService(PresetService.class, new PresetService() {
                @Override
                public List<String> list() {
                    return List.of("standard", "rpg");
                }

                @Override
                public boolean apply(String presetId, Path suiteDir, Consumer<String> reload) {
                    if (!"standard".equals(presetId)) {
                        return false;
                    }
                    appliedRoots.add(suiteDir);
                    reload.accept(presetId);
                    return true;
                }
            });
            runtime.start();
            runtime.registerCommands();
            PlatformPorts.Command command = ports.commands.get("suite");
            Actor console = Actor.unknown("console");

            command.execute(console, List.of("presets", "list"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Presets: standard, rpg")));

            ports.sent.clear();
            command.execute(console, List.of("presets", "apply", "standard"));
            assertEquals(List.of(tempDir.resolve("data").toAbsolutePath()), appliedRoots);
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Preset aplicado: standard. Módulos recargados.")));

            ports.sent.clear();
            command.execute(console, List.of("presets", "apply", "missing"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Preset desconocido: missing")));
        }
    }

    @Test
    void presetsCommandReportsAnInactivePackage() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();

            ports.commands.get("suite").execute(
                    Actor.unknown("console"), List.of("presets", "list"));

            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("El paquete presets no está activo.")));
        }
    }

    @Test
    void moduleCommandAndConfigFollowModuleLifecycle() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            PlatformPorts.Command command = ports.commands.get("suite");
            Actor console = Actor.unknown("console");

            Path jar = FixtureModules.buildCommandConfigJar(tempDir, "demo", "1.0.0");
            Path zip = FixtureModules.buildPackageZip(
                    tempDir, "demo", "1.0.0", "stable", jar, null);

            command.execute(console, List.of("install", zip.toString()));
            assertTrue(runtime.configs().find("demo").isPresent());

            ports.sent.clear();
            command.execute(console, List.of("demo", "echo", "hola"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.equals("echo:hola")));

            runtime.removeLocal("demo", "1.0.0", "stable", false);
            assertTrue(runtime.configs().find("demo").isEmpty());

            ports.sent.clear();
            command.execute(console, List.of("demo", "echo", "hola"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.contains("Subcomando desconocido")));
        }
    }

    @Test
    void rootCommandCanBeClosedAndRegisteredAgain() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            PlatformPorts.Registration first = runtime.registerCommands();
            assertTrue(ports.commands.containsKey("suite"));

            first.close();
            assertFalse(ports.commands.containsKey("suite"));

            PlatformPorts.Registration second = runtime.registerCommands();
            assertTrue(ports.commands.containsKey("suite"));
            second.close();
            assertFalse(ports.commands.containsKey("suite"));
        }
    }

    @Test
    void loadsCommandRootAndAliasesFromCommandsYml() throws Exception {
        writeCommands("""
                root: [suite, module]
                aliases:
                  - sm
                """);

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();

            PlatformPorts.Command command = ports.commands.get("suite");
            assertNotNull(command);
            assertEquals(List.of("sm"), command.aliases());

            Path jar = FixtureModules.buildCommandConfigJar(tempDir, "demo", "1.0.0");
            Path zip = FixtureModules.buildPackageZip(
                    tempDir, "demo", "1.0.0", "stable", jar, null);
            runtime.installLocal(zip, false);

            Actor console = Actor.unknown("console");
            command.execute(console, List.of("module", "help"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Uso: /suite module <comando>")));

            ports.sent.clear();
            command.execute(console, List.of("help"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Uso: /suite module <comando>")),
                    "the alias sm must consume the configured root");

            ports.sent.clear();
            command.execute(console, List.of("module", "demo", "echo", "hola"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.equals("echo:hola")));

            ports.sent.clear();
            command.execute(console, List.of("demo", "echo", "hola"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.equals("echo:hola")),
                    "the alias sm must route the same module tree");
        }
    }

    @Test
    void reloadsTheCommandRootWithoutTouchingModuleCommands() throws Exception {
        writeCommands("""
                root: [suite]
                aliases: [txf]
                """);

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            assertTrue(ports.commands.containsKey("suite"));

            Path jar = FixtureModules.buildCommandConfigJar(tempDir, "demo", "1.0.0");
            Path zip = FixtureModules.buildPackageZip(
                    tempDir, "demo", "1.0.0", "stable", jar, null);
            runtime.installLocal(zip, false);

            writeCommands("""
                    root: [tf]
                    aliases: [suite]
                    """);
            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.APPLIED, change.status());
            assertFalse(ports.commands.containsKey("suite"));
            assertTrue(ports.commands.containsKey("tf"));
            assertEquals(List.of("suite"), ports.commands.get("tf").aliases());
            assertEquals("tf", runtime.commands().root().first());
            assertFalse(runtime.commandRootRestartRequired());

            ports.sent.clear();
            ports.commands.get("tf").execute(Actor.unknown("console"), List.of("help"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Uso: /tf <comando>")));

            ports.sent.clear();
            ports.commands.get("tf").execute(
                    Actor.unknown("console"), List.of("demo", "echo", "hola"));
            assertTrue(ports.sent.stream().anyMatch(line -> line.equals("echo:hola")),
                    "module commands stay registered across a root change");
        }
    }

    @Test
    void reloadingTheSameRootIsIdempotent() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();

            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.UNCHANGED, change.status());
            assertTrue(ports.commands.containsKey("suite"));
            assertFalse(runtime.commandRootRestartRequired());
        }
    }

    @Test
    void builtInReloadCommandAppliesTheNewRoot() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            writeCommands("root: [tf]\n");

            ports.commands.get("suite").execute(Actor.unknown("console"), List.of("reload"));

            assertTrue(ports.commands.containsKey("tf"));
            assertFalse(ports.commands.containsKey("suite"));
            assertTrue(ports.sent.stream().anyMatch(
                    line -> line.equals("Raíz de comandos aplicada: /tf.")));
        }
    }

    @Test
    void failedUnregisterRequiresRestartInsteadOfPretendingSuccess() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            writeCommands("root: [tf]\n");
            ports.failClose = true;

            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.RESTART_REQUIRED, change.status());
            assertTrue(runtime.commandRootRestartRequired());
            assertTrue(ports.commands.containsKey("suite"));
            assertFalse(ports.commands.containsKey("tf"));

            assertEquals(CommandRootChange.Status.RESTART_REQUIRED,
                    runtime.reloadCommandRoot().status());
            assertThrows(IllegalStateException.class, runtime::registerCommands);
        }
    }

    @Test
    void failedNewRootRegistrationRestoresThePreviousRoot() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            writeCommands("root: [tf]\n");
            ports.failRegister.add("tf");

            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.FAILED, change.status());
            assertTrue(ports.commands.containsKey("suite"));
            assertFalse(ports.commands.containsKey("tf"));
            assertEquals("suite", runtime.commands().root().first());
            assertFalse(runtime.commandRootRestartRequired());
        }
    }

    @Test
    void invalidCommandsYmlDoesNotReplaceTheActiveRoot() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            runtime.registerCommands();
            writeCommands("root: [Suite]\n");

            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.FAILED, change.status());
            assertTrue(ports.commands.containsKey("suite"));
            assertEquals("suite", runtime.commands().root().first());
        }
    }

    @Test
    void appliesARootChangeBeforeThePlatformCommandIsRegistered() throws Exception {
        writeCommands("root: [suite]\n");

        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();
            writeCommands("root: [tf]\n");

            CommandRootChange change = runtime.reloadCommandRoot();

            assertEquals(CommandRootChange.Status.APPLIED, change.status());
            assertEquals("tf", runtime.commands().root().first());
            runtime.registerCommands();
            assertTrue(ports.commands.containsKey("tf"));
            assertFalse(ports.commands.containsKey("suite"));
        }
    }

    private void writeCommands(String yaml) throws Exception {
        Path file = tempDir.resolve("data/config/suite/commands.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml + "\nconfig-version: 1.0\n");
    }

    @Test
    void dispatchWithoutActivePackagesReturnsNoPipelineInsteadOfThrowing() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.registerPlatformService(ChatDelivery.class, new FakeDelivery());
            runtime.registerPlatformService(ActorDirectory.class, new FakeActors());
            runtime.registerPlatformService(PermissionChecker.class, PermissionChecker.ALLOW_ALL);
            runtime.start();
            MessageDispatch dispatch = runtime.services()
                .find(MessageDispatch.class)
                .orElseThrow();
            Message message = Message.builder()
                .type(MessageType.CHAT)
                .text("hello")
                .channel("chat")
                .build();

            assertTrue(runtime.pipelineAvailable(), runtime::pipelineError);
            assertNull(runtime.pipelineError());
            DispatchOutcome outcome = dispatch.dispatchAndReport(message);
            assertEquals(PipelineStatus.NO_PIPELINE, outcome.status());
            assertEquals(0, outcome.considered());
            assertEquals(0, outcome.delivered());
            assertEquals(0, outcome.silenced());
            assertTrue(outcome.outputs().isEmpty());
            assertFalse(outcome.hasOutputFailure());
            assertNotNull(runtime.pipelineTraces().lastTrace(message.id().toString()),
                "a dispatch must record its trace even when there is no pipeline");
        }
    }

    @Test
    void retiresTheLegacyHostAndDispatcherFacade() {
        assertThrows(ClassNotFoundException.class,
            () -> Class.forName("me.majhrs16.suite.host.SuiteHost"));
        assertThrows(ClassNotFoundException.class,
            () -> Class.forName("me.majhrs16.suite.host.MessageDispatcher"));
        assertFalse(java.util.Arrays.stream(SuiteRuntime.class.getMethods())
            .anyMatch(method -> method.getName().equals("host")),
            "SuiteRuntime must not expose the retired host facade");
    }

    @Test
    void buildsMessagePipelineFromActivePackagesAndDispatches() throws Exception {
        FakeDelivery delivery = new FakeDelivery();
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.registerPlatformService(ChatDelivery.class, delivery);
            runtime.registerPlatformService(ActorDirectory.class, new FakeActors());
            runtime.registerPlatformService(PermissionChecker.class, PermissionChecker.ALLOW_ALL);
            runtime.registerPlatformService(SyncConnector.class, new FakeLocalSink(runtime));
            runtime.start();

            assertTrue(runtime.installLocal(thirdPartyPackage("snakeyaml", "2.3.0"), false)
                    .isEmpty());
            assertTrue(runtime.installLocal(thirdPartyPackage("jackson-databind", "2.17.1"),
                    false).isEmpty());
            assertTrue(runtime.installLocal(packageFromProperty("logger.package"), false).isEmpty());
            assertTrue(runtime.installLocal(packageFromProperty("textformatter.package"), false)
                    .get(0).isSuccess());
            assertTrue(runtime.installLocal(packageFromProperty("chattranslator.package"), false)
                    .get(0).isSuccess());
            assertTrue(runtime.installLocal(packageFromProperty("iflow.package"), false)
                    .get(0).isSuccess());
            assertTrue(runtime.installLocal(packageFromProperty("iflow-16.package"), false)
                    .get(0).isSuccess());
            assertTrue(runtime.installLocal(packageFromProperty("sync-bus.package"), false)
                    .get(0).isSuccess());

            assertTrue(runtime.pipelineAvailable(), runtime::pipelineError);
            Actor sender = Actor.unknown("Steve").withLanguage(Language.EN);
            Message message = Message.builder()
                .type(MessageType.CHAT)
                .sender(sender)
                .direction(Direction.initiator())
                .text("hello")
                .channel("chat")
                .build();

            runtime.messageDispatch().dispatch(message);

            assertEquals(1, delivery.delivered.size());
            assertEquals("Steve", delivery.delivered.get(0).message().sender().name());
            assertNotNull(runtime.pipelineTraces().lastTrace(message.id().toString()));
            assertEquals(1, runtime.pipelineTraces().recentTraces().size());
        }
    }

    private static Path packageFromProperty(String name) {
        String path = System.getProperty(name);
        assertTrue(path != null && Files.isRegularFile(Path.of(path)),
                name + " must point to a built distribution");
        return Path.of(path);
    }

    private static Path thirdPartyPackage(String name, String version) {
        String dir = System.getProperty("thirdParty.dir");
        assertTrue(dir != null, "thirdParty.dir must be set by the build");
        Path zip = Path.of(dir, name + "-" + version + ".zip");
        assertTrue(Files.isRegularFile(zip), "missing dependency package: " + zip);
        return zip;
    }

    @Test
    void publishesStorageServiceAndClosesItWithTheRuntime() throws Exception {
        StorageService service;
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.start();

            service = runtime.services().find(StorageService.class).orElseThrow();
            assertEquals(StorageFormat.YAML, service.backend());
            assertTrue(Files.isRegularFile(
                    tempDir.resolve("data/config/storage/config.yml")));
        }

        assertThrows(StorageException.class, () -> service.module("demo"));
    }

    @Test
    void exposesAdapterPlatformServicesBeforeModulesActivate() throws Exception {
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            runtime.registerPlatformService(SuiteLogger.class, logger);
            runtime.start();

            assertTrue(runtime.services().find(SuiteLogger.class).isPresent());
            assertThrows(IllegalStateException.class,
                () -> runtime.registerPlatformService(String.class, "late"));
        }
    }

    @Test
    void operationsBeforeStartFailExplicitly() {
        SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger);

        assertThrows(IllegalStateException.class, runtime::snapshot);
        assertThrows(IllegalStateException.class,
                () -> runtime.installLocal(tempDir.resolve("missing.zip"), false));
    }

    @Test
    void debugEndpointStartsWhenEnabledAndStopsWithRuntime() throws Exception {
        String token = "suite-debug-token-regression";
        int port = freePort();
        System.setProperty("textformattersuite.debug.endpoint.enabled", "true");
        System.setProperty("textformattersuite.debug.endpoint.port", Integer.toString(port));
        System.setProperty("textformattersuite.debug.endpoint.token", token);
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + port + "/debug/state"))
            .header("X-Debug-Token", token)
            .GET()
            .build();
        try {
            try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
                runtime.start();

                HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                assertTrue(response.body().contains("\"channelsAvailable\":false"));
            }

            assertThrows(IOException.class, () -> client.send(
                request, HttpResponse.BodyHandlers.ofString()));
        } finally {
            System.clearProperty("textformattersuite.debug.endpoint.enabled");
            System.clearProperty("textformattersuite.debug.endpoint.port");
            System.clearProperty("textformattersuite.debug.endpoint.token");
        }
    }

    @Test
    void invalidDebugEndpointPortFailsExplicitly() throws Exception {
        System.setProperty("textformattersuite.debug.endpoint.enabled", "true");
        System.setProperty("textformattersuite.debug.endpoint.port", "not-a-port");
        System.setProperty("textformattersuite.debug.endpoint.token", "suite-debug-token");
        try (SuiteRuntime runtime = new SuiteRuntime(tempDir.resolve("data"), ports, logger)) {
            IllegalStateException failure = assertThrows(
                IllegalStateException.class, runtime::start);
            assertTrue(failure.getMessage().contains("port"));
        } finally {
            System.clearProperty("textformattersuite.debug.endpoint.enabled");
            System.clearProperty("textformattersuite.debug.endpoint.port");
            System.clearProperty("textformattersuite.debug.endpoint.token");
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private record Delivered(Actor recipient, Component rendered, Message message) {}

    private static final class FakeDelivery implements ChatDelivery {

        private final List<Delivered> delivered = new ArrayList<>();

        @Override
        public void deliver(Actor recipient, Component rendered, Message original) {
            delivered.add(new Delivered(recipient, rendered, original));
        }

        @Override
        public void deliverConsole(Component rendered) {
            // Not used by the initiator-only assertion.
        }

        @Override
        public void playSound(Actor recipient, SoundSpec sound) {
            // No-op: sounds are not part of this pipeline assertion.
        }

        @Override
        public boolean hasSound(String soundName) {
            return true;
        }
    }

    /**
     * Local sink registered by the test adapter. It resolves the host
     * {@link LocalDelivery} lazily, exactly like the production
     * {@code LocalSyncSink} published by {@code sync-bukkit}/{@code sync-fabric}.
     */
    private static final class FakeLocalSink implements SyncConnector {

        private final SuiteRuntime runtime;

        private FakeLocalSink(SuiteRuntime runtime) {
            this.runtime = runtime;
        }

        @Override
        public String name() {
            return "test";
        }

        @Override
        public SyncSurface surface() {
            return SyncSurface.lcm("test", SyncSurface.CURRENT_CONTRACT_VERSION);
        }

        @Override
        public SyncResult deliver(DeliveryEnvelope envelope) {
            LocalDelivery delivery = runtime.services().find(LocalDelivery.class).orElse(null);
            if (delivery == null) {
                return new SyncResult.HostFailure("LocalDelivery is not registered");
            }
            return new SyncResult.Ok(delivery.deliver(envelope));
        }

        @Override
        public DeliverySemantics deliverySemantics() {
            return DeliverySemantics.EXACTLY_ONCE;
        }

        @Override
        public Ordering ordering() {
            return Ordering.GLOBAL;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void send(Message message) {
            throw new UnsupportedOperationException("local sink requires message.deliver");
        }

        @Override
        public void setListener(SyncListener listener) {
        }
    }

    private static final class FakeActors implements ActorDirectory {

        private static final Actor CONSOLE = Actor.console("Console", Language.EN);

        @Override
        public List<Actor> onlinePlayers() {
            return List.of();
        }

        @Override
        public Optional<Actor> byUuid(java.util.UUID uuid) {
            return Optional.empty();
        }

        @Override
        public Optional<Actor> byName(String name) {
            return Optional.empty();
        }

        @Override
        public Actor console() {
            return CONSOLE;
        }
    }

    private static final class FakePorts implements PlatformPorts {

        private final List<String> sent = new ArrayList<>();
        private final List<Message> delivered = new ArrayList<>();
        private final Map<String, Command> commands = new LinkedHashMap<>();
        private final Set<String> failRegister = new HashSet<>();
        private boolean failClose;

        @Override
        public PlatformInfo info() {
            return PlatformInfo.current("test", "1.0");
        }

        @Override
        public void deliver(Message message) {
            delivered.add(message);
        }

        @Override
        public void send(Actor recipient, String message) {
            sent.add(message);
        }

        @Override
        public Optional<Actor> findActor(String name) {
            return Optional.empty();
        }

        @Override
        public List<Actor> onlineActors() {
            return List.of();
        }

        @Override
        public boolean hasPermission(Actor actor, String permission) {
            return true;
        }

        @Override
        public Registration registerCommand(Command command) {
            if (failRegister.contains(command.name())) {
                throw new IllegalStateException("cannot register " + command.name());
            }
            commands.put(command.name(), command);
            return () -> {
                if (failClose) {
                    throw new IllegalStateException("cannot unregister " + command.name());
                }
                commands.remove(command.name());
            };
        }
    }
}
