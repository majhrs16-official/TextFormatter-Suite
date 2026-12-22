package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Channel;
import me.majhrs16.suite.api.message.Formats;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.pipeline.DeliverySummary;
import me.majhrs16.suite.api.pipeline.OutputOutcome;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.velocity.TransportException;
import me.majhrs16.suite.api.velocity.VelocityBackendTransport;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;
import me.majhrs16.suite.api.velocity.VelocityWorldDirectory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityEnginesTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final long AWAIT_MILLIS = 5_000L;

    private final List<AutoCloseable> closeables = new ArrayList<>();

    @AfterEach
    void closeAll() {
        Collections.reverse(closeables);
        for (AutoCloseable closeable : closeables) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Each test asserts the behavior it owns; cleanup is best effort.
            }
        }
    }

    @Test
    void routesToConfiguredWorldsAndAcknowledgesResults() throws Exception {
        Fixture fixture = fixture(Map.of("chat.global", List.of(
            new VelocityRoutes.Destination("survival", "world_nether"),
            new VelocityRoutes.Destination("creative", null))));
        Backend survival = fixture.backend("survival", Set.of("world", "world_nether"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);
        assertEquals(Set.of("world", "world_nether"), survival.worlds.loadedWorlds());
        assertEquals(Set.of("world"), creative.worlds.loadedWorlds());

        Message outgoing = message(UUID.randomUUID(), "chat.global");
        survival.state.send(outgoing);

        await(() -> survival.dispatch.messages.size() == 1
            && creative.dispatch.messages.size() == 1);
        assertEquals("world_nether",
            survival.dispatch.messages.get(0).direction().qualifier());
        assertNull(creative.dispatch.messages.get(0).direction().qualifier());
        for (Message received : List.of(
                survival.dispatch.messages.get(0), creative.dispatch.messages.get(0))) {
            assertNotNull(received.origin());
            assertEquals("velocity", received.origin().sinkBackend());
            assertEquals(outgoing.id(), received.origin().remoteMessageId());
            assertEquals("survival", received.origin().sourceServer());
        }
        try {
            await(() -> fixture.proxy.metrics().count("result.ack") == 2L);
        } catch (AssertionError failure) {
            throw new AssertionError("proxy=" + fixture.proxy.metrics().snapshot()
                + " survival=" + survival.state.metrics().snapshot()
                + " creative=" + creative.state.metrics().snapshot(), failure);
        }
        assertEquals(2L, fixture.proxy.metrics().count("result.DELIVERED"));
        assertEquals(2L, fixture.proxy.metrics().count("ack.delivery"));
        assertEquals(0L, fixture.proxy.metrics().count("result.REJECTED"));
        assertEquals(1L, survival.state.metrics().count("ack.route"));
        assertEquals(1L, survival.state.metrics().count("delivery.ack"));
        assertEquals(1L, creative.state.metrics().count("delivery.ack"));
        assertEquals(0L, fixture.proxy.metrics().count("nack.delivery"));
    }

    @Test
    void multiWorldDestinationsDeliverOncePerWorldAndTotalFailureNacks() throws Exception {
        Fixture fixture = fixture(Map.of("chat.multi", List.of(
            new VelocityRoutes.Destination("survival", "world"),
            new VelocityRoutes.Destination("survival", "world_nether"))));
        Backend survival = fixture.backend("survival", Set.of("world", "world_nether"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);
        survival.dispatch.responder = message -> outcome(PipelineStatus.READY,
            new DeliverySummary(1, 0, 0, 0, 0, 0), true);

        survival.state.send(message(UUID.randomUUID(), "chat.multi"));

        await(() -> survival.dispatch.messages.size() == 2
            && fixture.proxy.metrics().count("result.ack") == 2L);
        Set<String> worlds = new LinkedHashSet<>();
        for (Message received : survival.dispatch.messages) {
            worlds.add(received.direction().qualifier());
        }
        assertEquals(Set.of("world", "world_nether"), worlds);
        assertEquals(2L, fixture.proxy.metrics().count("result.DELIVERED"));
        assertEquals(0L, fixture.proxy.metrics().count("delivery.nack"));

        Fixture failing = fixture(Map.of("chat.fail", List.of(
            new VelocityRoutes.Destination("survival", null))));
        Backend failingBackend = failing.backend("survival", Set.of("world"));
        Backend unusedCreative = failing.backend("creative", Set.of("world"));
        failing.start(failingBackend, unusedCreative);
        failingBackend.dispatch.responder = message -> outcome(PipelineStatus.READY,
            new DeliverySummary(0, 0, 0, 1, 0, 0), true);
        Message failed = message(UUID.randomUUID(), "chat.fail");
        failingBackend.state.send(failed);
        await(() -> failing.proxy.metrics().count("result.REJECTED") == 1L);
        assertEquals(1L, failing.proxy.metrics().count("nack.delivery"));
        assertEquals(0L, failing.proxy.metrics().count("ack.delivery"));
        await(() -> failing.proxy.metrics().count("result.ack") == 1L);
    }

    @Test
    void externalDeliverySummaryDoesNotAcknowledgeWithoutLocalOutcome() throws Exception {
        Fixture fixture = fixture(Map.of("chat.external", List.of(
            new VelocityRoutes.Destination("survival", null))));
        Backend survival = fixture.backend("survival", Set.of("world"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);
        survival.dispatch.responder = message -> new DispatchOutcome(
            PipelineStatus.READY, 1, 1, 0, 0, 0, 0, 0,
            List.of(new OutputOutcome("sync.discord",
                new SyncResult.Ok(new DeliverySummary(1, 0, 0, 0, 0, 0)))));

        survival.state.send(message(UUID.randomUUID(), "chat.external"));

        await(() -> fixture.proxy.metrics().count("nack.delivery") == 1L);
        assertEquals(0L, fixture.proxy.metrics().count("ack.delivery"));
        assertEquals(0L, survival.state.metrics().count("delivery.ack"));
    }

    @Test
    void externalDeliverySummaryFailureDoesNotInvalidateSuccessfulLocalOutcome() throws Exception {
        Fixture fixture = fixture(Map.of("chat.isolation", List.of(
            new VelocityRoutes.Destination("survival", null))));
        Backend survival = fixture.backend("survival", Set.of("world"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);
        survival.dispatch.responder = message -> new DispatchOutcome(
            PipelineStatus.READY, 1, 2, 0, 0, 1, 0, 0,
            List.of(
                new OutputOutcome("sync.local",
                    new SyncResult.Ok(new DeliverySummary(1, 0, 0, 0, 0, 0))),
                new OutputOutcome("sync.discord",
                    new SyncResult.Ok(new DeliverySummary(1, 0, 0, 1, 0, 0)))));

        survival.state.send(message(UUID.randomUUID(), "chat.isolation"));

        await(() -> fixture.proxy.metrics().count("result.ack") == 1L);
        await(() -> survival.state.metrics().count("delivery.ack") == 1L);
        assertEquals(1L, fixture.proxy.metrics().count("ack.delivery"));
        assertEquals(0L, fixture.proxy.metrics().count("nack.delivery"));
        assertEquals(0L, fixture.proxy.metrics().count("result.REJECTED"));
    }

    @Test
    void missingWorldQueriesBackendThenRejectsExplicitly() throws Exception {
        Fixture fixture = fixture(Map.of("chat.world", List.of(
            new VelocityRoutes.Destination("survival", "world_end"))));
        Backend survival = fixture.backend("survival", Set.of("world"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);

        survival.state.send(message(UUID.randomUUID(), "chat.world"));

        await(() -> fixture.proxy.metrics().count("nack.route") == 1L);
        assertEquals(1L, fixture.proxy.metrics().count("error.UNKNOWN_WORLD"));
        assertTrue(survival.dispatch.messages.isEmpty());
        assertTrue(creative.dispatch.messages.isEmpty());
        assertEquals(1L, survival.state.metrics().count("world.report.sent"));

        survival.worlds.setWorlds(Set.of("world", "world_end"));
        await(() -> survival.worlds.loadedWorlds().contains("world_end"));
        survival.state.send(message(UUID.randomUUID(), "chat.world"));
        await(() -> survival.dispatch.messages.size() == 1);
        assertEquals("world_end", survival.dispatch.messages.get(0).direction().qualifier());
    }

    @Test
    void stoppedBackendNacksFramesWhileDownAndRestartRegistersAgain() throws Exception {
        Fixture fixture = fixture(Map.of("chat.global", List.of(
            new VelocityRoutes.Destination("survival", null))));
        Backend survival = fixture.backend("survival", Set.of("world"));
        Backend creative = fixture.backend("creative", Set.of("world"));
        fixture.start(survival, creative);

        survival.state.stop();
        await(() -> survival.state.state() == VelocityClientEngine.LifecycleState.DOWN);
        fixture.deliverDeliverForTest(survival, message(UUID.randomUUID(), "chat.global"));
        await(() -> survival.state.metrics().count("nack.sent.delivery") == 1L);
        assertEquals(0L, survival.state.metrics().count("delivery.ack"));
        assertTrue(survival.dispatch.messages.isEmpty());

        survival.link.carrier = true;
        survival.state.start();
        await(() -> survival.state.state()
            == VelocityClientEngine.LifecycleState.REGISTERED, 8_000L);
        assertEquals("survival", survival.state.assignedServer());
        assertTrue(survival.state.metrics().count("register.attempt") >= 2L);
        assertTrue(survival.state.metrics().count("lifecycle.started") >= 2L);
    }

    private Fixture fixture(Map<String, List<VelocityRoutes.Destination>> routeMap)
            throws Exception {
        VelocitySecurityConfig security = security();
        VelocityRetryPolicy retry = new VelocityRetryPolicy(2_000L, 8, 10L, 80L, 2.0);
        VelocityProxyConfig proxyConfig = new VelocityProxyConfig(
            security, Duration.ofSeconds(5), Duration.ofMillis(120),
            new VelocityRoutes(new LinkedHashMap<>(routeMap)), retry,
            Duration.ofMinutes(10), 1_000, Duration.ofMinutes(10), 1_000,
            128, 128, Duration.ofMillis(500));
        VelocityClientConfig clientConfig = new VelocityClientConfig(
            security, 1, 1, retry, Duration.ofMinutes(10), 1_000,
            Duration.ofMinutes(10), 1_000, 128, 128, 128, 2);
        ProxyLink proxyTransport = new ProxyLink();
        VelocityProxyEngine proxy = new VelocityProxyEngine(proxyTransport,
            proxyConfig, secret(), System::currentTimeMillis, null);
        closeables.add(proxy);
        return new Fixture(proxy, proxyTransport, clientConfig);
    }

    private static VelocitySecurityConfig security() {
        return new VelocitySecurityConfig(
            new VelocitySecurityConfig.Environment("VELOCITY_TEST_SECRET"),
            Duration.ofSeconds(120));
    }

    private static Secret secret() {
        return new Secret(KEY);
    }

    private static Message message(UUID id, String channel) {
        Actor sender = new Actor(UUID.randomUUID(), "Alice",
            Actor.ActorKind.PLAYER, Language.ES, null);
        return Message.builder()
            .id(id)
            .type(MessageType.CHAT)
            .sender(sender)
            .channel(channel)
            .messages(new Formats(new String[]{"hola"}, new String[]{"<verde>hola</verde>"}))
            .build();
    }

    private static DispatchOutcome outcome(PipelineStatus status,
                                           DeliverySummary summary, boolean local) {
        List<OutputOutcome> outputs = local
            ? List.of(new OutputOutcome("sync.local", new SyncResult.Ok(summary)))
            : List.of();
        return new DispatchOutcome(status, summary.total(), summary.delivered(), 0,
            summary.redirected(), summary.failed(), summary.queued(),
            summary.discarded(), outputs);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        await(condition, AWAIT_MILLIS);
    }

    private static void await(BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10L);
        }
        assertTrue(condition.getAsBoolean(), "condition not met before timeout");
    }

    private final class Fixture {
        final VelocityProxyEngine proxy;
        final ProxyLink proxyLink;
        final VelocityClientConfig clientConfig;

        Fixture(VelocityProxyEngine proxy, ProxyLink proxyLink,
                VelocityClientConfig clientConfig) {
            this.proxy = proxy;
            this.proxyLink = proxyLink;
            this.clientConfig = clientConfig;
        }

        Backend backend(String server, Set<String> worlds) {
            Backend backend = new Backend(server, worlds, proxyLink, clientConfig);
            proxyLink.links.put(server, backend.link);
            proxyLink.connected.add(server);
            return backend;
        }

        void start(Backend... backends) throws Exception {
            proxy.start();
            for (Backend backend : backends) {
                proxyLink.listenConnected(backend.server);
            }
            for (Backend backend : backends) {
                backend.state.start();
                closeables.add(backend);
            }
            for (Backend backend : backends) {
                await(() -> backend.state.state()
                    == VelocityClientEngine.LifecycleState.REGISTERED);
            }
            await(() -> proxy.metrics().count("server.connected") >= backends.length);
        }

        void deliverDeliverForTest(Backend backend, Message message) throws Exception {
            VelocityEnvelopes.Deliver deliver = new VelocityEnvelopes.Deliver(
                message.id(), backend.server, message.channel(), message.type().name(),
                null, message);
            byte[] payload = VelocityEnvelopes.encode(deliver);
            VelocityFrameCodec codec = new VelocityFrameCodec(
                new Secret(KEY), 120_000L,
                new ReplayGuard(128), System::currentTimeMillis);
            try {
                VelocityFrame frame = codec.create(VelocityFrameType.DELIVER,
                    true, false, payload);
                byte[] encoded = codec.encode(frame);
                backend.link.inbound(encoded);
            } finally {
                codec.close();
            }
        }
    }

    private static final class Backend implements AutoCloseable {
        final String server;
        final WorldDirectory worlds;
        final RecordingDispatch dispatch = new RecordingDispatch();
        final Link link;
        final VelocityClientEngine state;

        Backend(String server, Set<String> loadedWorlds, ProxyLink proxyLink,
                VelocityClientConfig config) {
            this.server = server;
            this.worlds = new WorldDirectory(new LinkedHashSet<>(loadedWorlds));
            this.link = new Link(server, proxyLink);
            this.state = new VelocityClientEngine(link, worlds, dispatch, config,
                secret(), System::currentTimeMillis, null, () -> Set.of("local"));
        }

        @Override
        public void close() {
            state.close();
            worlds.close();
        }
    }

    private static final class RecordingDispatch implements MessageDispatch {
        final List<Message> messages = new CopyOnWriteArrayList<>();
        volatile Function<Message, DispatchOutcome> responder = message ->
            outcome(PipelineStatus.READY,
                new DeliverySummary(1, 0, 0, 0, 0, 0), true);

        @Override
        public void dispatch(Message message) {
            dispatchAndReport(message);
        }

        @Override
        public DispatchOutcome dispatchAndReport(Message message) {
            messages.add(message);
            return responder.apply(message);
        }
    }

    private static final class ProxyLink implements VelocityProxyTransport {
        final Map<String, Link> links = new LinkedHashMap<>();
        final Set<String> connected = new LinkedHashSet<>();
        volatile Listener listener;
        volatile boolean closed;

        @Override
        public void start(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void send(String server, byte[] frame) throws TransportException {
            if (closed) {
                throw new TransportException("CLOSED");
            }
            if (!connected.contains(server) || !links.containsKey(server)) {
                throw new TransportException("SERVER_OFFLINE " + server);
            }
            links.get(server).inbound(frame);
        }

        @Override
        public Set<String> registeredServers() {
            return Set.copyOf(links.keySet());
        }

        @Override
        public boolean isConnected(String server) {
            return connected.contains(server);
        }

        @Override
        public void close() {
            closed = true;
        }

        void deliverFrame(String server, byte[] frame) {
            Listener current = listener;
            if (current != null) {
                current.onFrame(server, frame.clone());
            }
        }

        void listenConnected(String server) {
            Listener current = listener;
            if (current != null) {
                current.onServerConnected(server);
            }
        }
    }

    private static final class Link implements VelocityBackendTransport {
        final String server;
        final ProxyLink proxy;
        volatile boolean carrier = true;
        volatile boolean closed;
        volatile java.util.function.Consumer<byte[]> listener;

        Link(String server, ProxyLink proxy) {
            this.server = server;
            this.proxy = proxy;
        }

        @Override
        public void start(java.util.function.Consumer<byte[]> listener) {
            this.listener = listener;
            this.closed = false;
        }

        @Override
        public SendStatus send(byte[] frame) {
            if (!carrier) {
                return SendStatus.NO_CARRIER;
            }
            proxy.deliverFrame(server, frame);
            return SendStatus.OK;
        }

        @Override
        public boolean hasCarrier() {
            return carrier;
        }

        @Override
        public void close() {
            closed = true;
        }

        void inbound(byte[] frame) {
            java.util.function.Consumer<byte[]> current = listener;
            if (current != null) {
                current.accept(frame.clone());
            }
        }
    }

    private static final class WorldDirectory implements VelocityWorldDirectory {
        private final List<java.util.function.Consumer<Set<String>>> subscribers =
            new CopyOnWriteArrayList<>();
        private volatile Set<String> worlds;
        private volatile boolean closed;

        WorldDirectory(Set<String> worlds) {
            this.worlds = Set.copyOf(worlds);
        }

        @Override
        public Set<String> loadedWorlds() {
            if (closed) {
                throw new IllegalStateException("world directory is closed");
            }
            return worlds;
        }

        @Override
        public AutoCloseable subscribe(java.util.function.Consumer<Set<String>> listener) {
            if (closed) {
                throw new IllegalStateException("world directory is closed");
            }
            subscribers.add(listener);
            return () -> subscribers.remove(listener);
        }

        void setWorlds(Set<String> next) {
            worlds = Set.copyOf(next);
            for (java.util.function.Consumer<Set<String>> subscriber : subscribers) {
                subscriber.accept(worlds);
            }
        }

        @Override
        public void close() {
            closed = true;
            subscribers.clear();
        }
    }
}
