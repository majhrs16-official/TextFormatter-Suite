package me.majhrs16.suite.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.majhrs16.suite.api.iflow.IflowBackend;
import me.majhrs16.suite.api.iflow.IflowHub;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.iflow.Router;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.message.SoundSpec;
import me.majhrs16.suite.api.pipeline.StageStatus;
import me.majhrs16.suite.api.render.ChatDelivery;
import me.majhrs16.suite.api.runtime.EventBus;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.runtime.PlatformInfo;
import me.majhrs16.suite.api.runtime.ResourceTracker;
import me.majhrs16.suite.api.runtime.Scheduler;
import me.majhrs16.suite.api.runtime.ServiceRegistry;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.iflow.Iflow16Activator;
import me.majhrs16.suite.iflow.Iflow32Activator;
import me.majhrs16.suite.iflow.hub.IflowActivator;
import me.majhrs16.suite.iflow.vm.engine.VmPolicyEngine;
import me.majhrs16.suite.iflow.vm.engine.v3.Iflow32Router;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * V4 acceptance: a real message crosses the production pipeline with a v3
 * guest policy, while the 16-bit line remains installed and selectable.
 *
 * <p>The test activates the real {@link Iflow32Activator},
 * {@link Iflow16Activator} and {@link IflowActivator}, builds a
 * {@link PipelineEngine} over the real route/format/sync stages and dispatches
 * two messages. The v3 policy reads {@code message.content}: {@code b*}
 * cancels, anything else is delivered. A fallback to the pass-through 16-bit
 * engine would deliver {@code block me}, so the drop assertion fails closed.
 * The hub is also queried for the 16-bit router to prove that the legacy line
 * remains selectable without becoming the active backend.</p>
 */
class Iflow32PipelineAcceptanceTest {

    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private static final Actor STEVE = new Actor(
            UUID.fromString("11111111-1111-1111-1111-111111111111"), "Steve",
            Actor.ActorKind.PLAYER, Language.EN, null);
    private static final Actor ALEX = new Actor(
            UUID.fromString("22222222-2222-2222-2222-222222222222"), "Alex",
            Actor.ActorKind.PLAYER, Language.ES, null);
    private static final Actor CONSOLE = Actor.console("Server", Language.EN);

    @TempDir
    Path dir;

    @Test
    void realMessageCrossesPipelineWithV3PolicyAndBothLinesRemainSelectable() throws Exception {
        Path configDir = dir.resolve("config");
        writeSuiteConfig(configDir);
        writeChannel(configDir);

        Path vm32Dir = Files.createDirectories(dir.resolve("iflow-32"));
        copyPolicy(vm32Dir);
        Path vm16Dir = Files.createDirectories(dir.resolve("iflow-16"));
        Path hubDir = Files.createDirectories(dir.resolve("iflow"));
        Path hubConfig = hubDir.resolve("config/iflow/config.yml");
        Files.createDirectories(hubConfig.getParent());
        Files.writeString(hubConfig, """
                engine: iflow-32
                fallback-on-unavailable: true
                config-version: 1.0
                """);

        FakeContext vm32 = new FakeContext(vm32Dir, "iflow-32");
        FakeContext vm16 = new FakeContext(vm16Dir, "iflow-16");
        FakeContext hubContext = new FakeContext(hubDir, "iflow");
        RecordingDelivery delivery = new RecordingDelivery();
        try {
            new Iflow32Activator().start(vm32);
            new Iflow16Activator().start(vm16);

            IflowBackend backend32 = vm32.services.find(IflowBackend.class).orElseThrow();
            IflowBackend backend16 = vm16.services.find(IflowBackend.class).orElseThrow();
            assertTrue(backend32.isAvailable(), "v3 policy must load");
            assertEquals(Iflow32Router.class, backend32.router().getClass());
            String policyHash = ((Iflow32Router) backend32.router()).policySha256();
            assertNotNull(policyHash);
            assertFalse(policyHash.isBlank(), "the v3 policy must be hashed");

            hubContext.services.register(IflowBackend.class, backend32);
            hubContext.services.register(IflowBackend.class, backend16);
            new IflowActivator().start(hubContext);

            IflowHub hub = hubContext.services.find(IflowHub.class).orElseThrow();
            assertEquals("iflow-32", hub.activeBackend());
            assertSame(backend32.router(), hub.router());
            assertTrue(hub.availableBackends().containsAll(List.of("iflow-32", "iflow-16")));

            Router router16 = hub.router("iflow-16");
            assertNotNull(router16, "iflow-16 must remain selectable");
            assertEquals(VmPolicyEngine.class, router16.getClass());
            assertNotSame(hub.router(), router16);
            RouteOutcome legacy = router16.route(chat(STEVE, "block me"), ALEX);
            assertEquals(PolicyTarget.LOG, legacy.decision().target(),
                    "the 16-bit line must remain functional and would deliver this text");

            try (HostFixture.Pipeline pipeline = HostFixture.bootstrapWithHub(
                    configDir, PermissionChecker.ALLOW_ALL, null, NoopLogger.INSTANCE,
                    delivery, new TestDirectory(List.of(STEVE, ALEX), CONSOLE), hub)) {
                PipelineOutcome blocked = pipeline.dispatch(chat(STEVE, "block me"));
                assertEquals(0, blocked.delivered(),
                        "the v3 policy must cancel the event");
                assertEquals(1, blocked.silenced());
                assertTrue(blocked.trace().entries().stream()
                        .anyMatch(entry -> "route".equals(entry.stageId())
                                && entry.status() == StageStatus.DROP));
                assertTrue(delivery.toPlayers.isEmpty(),
                        "a cancelled event must not reach the local sync stage");

                PipelineOutcome allowed = pipeline.dispatch(chat(STEVE, "allow me"));
                assertEquals(1, allowed.delivered());
                assertTrue(allowed.trace().entries().stream()
                        .anyMatch(entry -> "route".equals(entry.stageId())
                                && entry.status() == StageStatus.RUN));
                assertEquals(1, delivery.toPlayers.size());
                assertTrue(delivery.toPlayers.get(0).contains("allow me"),
                        delivery.toPlayers.get(0));
                assertEquals(ALEX, delivery.playerTargets.get(0));
            }
        } finally {
            hubContext.close();
            vm16.close();
            vm32.close();
        }
    }

    private static Message chat(Actor sender, String text) {
        return Message.builder()
                .type(MessageType.CHAT)
                .sender(sender)
                .direction(Direction.others())
                .text(text)
                .channel("chat")
                .build();
    }

    private static void writeSuiteConfig(Path configDir) throws IOException {
        Files.createDirectories(configDir.resolve("suite"));
        Files.writeString(configDir.resolve("suite/config.yml"), """
                general:
                  language: en
                pipeline:
                  - route
                  - format
                  - sync
                config-version: 1.0
                """);
    }

    private static void writeChannel(Path configDir) throws IOException {
        Files.createDirectories(configDir.resolve("textformatter/channels"));
        Files.writeString(configDir.resolve("textformatter/channels/chat.yml"), """
                name: chat
                messages:
                  - '<gray>%content%</gray>'
                config-version: 1.0
                """);
    }

    private static void copyPolicy(Path dir) throws IOException {
        try (InputStream rom = Iflow32PipelineAcceptanceTest.class.getResourceAsStream(
                "/rom/v3/policy-bus.rom")) {
            if (rom == null) {
                throw new IOException("missing test resource /rom/v3/policy-bus.rom");
            }
            Files.copy(rom, dir.resolve(Iflow32Router.POLICY_FILE));
        }
    }

    private static final class RecordingDelivery implements ChatDelivery {
        private final List<Actor> playerTargets = new ArrayList<>();
        private final List<String> toPlayers = new ArrayList<>();

        @Override
        public void deliver(Actor recipient, Component rendered, Message original) {
            playerTargets.add(recipient);
            toPlayers.add(PLAIN.serialize(rendered));
        }

        @Override public void deliverConsole(Component rendered) { }
        @Override public void playSound(Actor recipient, SoundSpec sound) { }
        @Override public boolean hasSound(String soundName) { return false; }
    }

    private static final class TestDirectory implements ActorDirectory {
        private final List<Actor> online;
        private final Actor console;

        private TestDirectory(List<Actor> online, Actor console) {
            this.online = online;
            this.console = console;
        }

        @Override public List<Actor> onlinePlayers() { return online; }
        @Override public Optional<Actor> byUuid(UUID uuid) { return Optional.empty(); }
        @Override public Optional<Actor> byName(String name) { return Optional.empty(); }
        @Override public Actor console() { return console; }
    }

    private static final class FakeContext implements ModuleContext {
        private final Path configDir;
        private final String moduleId;
        private final SimpleRegistry services = new SimpleRegistry();
        private final SimpleEventBus events = new SimpleEventBus();
        private final SimpleResources resources = new SimpleResources();
        private final StorageService storage;

        private FakeContext(Path configDir, String moduleId) {
            this.configDir = configDir;
            this.moduleId = moduleId;
            this.storage = StorageBootstrap.open(configDir, NoopLogger.INSTANCE);
            services.register(StorageService.class, storage);
        }

        @Override public String moduleId() { return moduleId; }
        @Override public Path configDir() { return configDir; }
        @Override public PluginLogger logger() { return NoopLogger.INSTANCE; }
        @Override public ServiceRegistry services() { return services; }
        @Override public EventBus events() { return events; }
        @Override public Scheduler scheduler() {
            throw new UnsupportedOperationException("scheduler not used");
        }
        @Override public ResourceTracker resources() { return resources; }
        @Override public PlatformInfo platform() {
            return new PlatformInfo("test", "1.0", "x86_64", "linux", 17);
        }
        @Override public void close() {
            resources.releaseAll();
            storage.close();
        }
    }

    private enum NoopLogger implements PluginLogger {
        INSTANCE;

        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    }

    private static final class SimpleRegistry implements ServiceRegistry {
        private final Map<Class<?>, List<Object>> services = new LinkedHashMap<>();

        @Override
        public <T> Registration register(Class<T> type, T service) {
            services.computeIfAbsent(type, key -> new ArrayList<>()).add(service);
            return () -> services.getOrDefault(type, List.of()).remove(service);
        }

        @Override
        public <T> Optional<T> find(Class<T> type) {
            List<Object> values = services.getOrDefault(type, List.of());
            return values.isEmpty() ? Optional.empty() : Optional.of(type.cast(values.get(0)));
        }

        @Override
        public <T> List<T> findAll(Class<T> type) {
            List<T> result = new ArrayList<>();
            for (Object value : services.getOrDefault(type, List.of())) {
                result.add(type.cast(value));
            }
            return result;
        }
    }

    private static final class SimpleEventBus implements EventBus {
        @Override
        public <E> Subscription subscribe(Class<E> eventType, Consumer<E> listener) {
            return new Subscription() {
                private boolean active = true;

                @Override public void unsubscribe() { active = false; }
                @Override public boolean isActive() { return active; }
            };
        }

        @Override public void publish(Object event) { }
    }

    private static final class SimpleResources implements ResourceTracker {
        private final List<AutoCloseable> resources = new ArrayList<>();
        private boolean released;

        @Override
        public <T extends AutoCloseable> T track(T resource) {
            resources.add(resource);
            return resource;
        }

        @Override
        public Registration onRelease(Runnable cleanup) {
            return () -> { };
        }

        @Override
        public void releaseAll() {
            if (released) {
                return;
            }
            released = true;
            for (int i = resources.size() - 1; i >= 0; i--) {
                try {
                    resources.get(i).close();
                } catch (Exception ignored) {
                    // test double
                }
            }
        }

        @Override public boolean isReleased() { return released; }
    }
}
