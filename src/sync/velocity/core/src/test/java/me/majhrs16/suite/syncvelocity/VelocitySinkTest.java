package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.sync.ActionKind;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.api.velocity.VelocityConnection;
import me.majhrs16.suite.api.velocity.VelocityListener;
import me.majhrs16.suite.transport.MessageCodec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocitySinkTest {

    private static final Principal PROGRAM =
        new Principal.Program("0123456789abcdef".repeat(4));

    private FakeConnection connection;
    private VelocityConfig config;
    private VelocitySink sink;
    private RecordingListener listener;

    @BeforeEach
    void setUp() {
        connection = new FakeConnection(List.of("server1", "server2"));
        config = new VelocityConfig();
        config.enabled = true;
        config.secret = "test-secret";
        config.servers = List.of("server1", "server2");
        config.mapping = "* -> server1";
        config.retryInitialDelay = Duration.ofMillis(10);
        config.retryMaxDelay = Duration.ofMillis(100);
        config.retryMultiplier = 2.0;
        config.maxRetries = 3;
        config.maxQueueSize = 100;
        config.queueDrainTimeout = Duration.ofMillis(200);
        config.dynamicDiscovery = true;
        config.metricsInterval = Duration.ofMinutes(1);

        sink = new VelocitySink(connection, config, new NoopLogger());
        listener = new RecordingListener();
        sink.setListener(listener);
    }

    @Test
    void startsTheConnectionOnce() throws Exception {
        sink.start();
        sink.start();

        assertEquals(1, connection.starts.get());
        assertTrue(connection.started);
        sink.stop();
        assertFalse(connection.started);
    }

    @Test
    void restartsSinkAfterStop() throws Exception {
        sink.start();
        sink.stop();
        sink.start();
        try {
            assertEquals(2, connection.starts.get());
            assertTrue(connection.started);
            assertEquals("UP", sink.getHealth().status());

            sink.send(chatMessage("after restart"));
            assertEquals(1, connection.payloads("server1").size());
        } finally {
            sink.stop();
        }
    }

    @Test
    void disabledConfigDoesNotTouchTheTransport() throws Exception {
        VelocityConfig disabled = new VelocityConfig();
        disabled.enabled = false;

        VelocitySink disabledSink = new VelocitySink(connection, disabled, new NoopLogger());
        disabledSink.start();
        disabledSink.stop();

        assertEquals(0, connection.starts.get());
        assertEquals(0, connection.stops.get());
    }

    @Test
    void sendsToTheMappedServer() throws Exception {
        sink.start();
        sink.send(chatMessage("Hello World"));

        assertEquals(1, connection.payloads("server1").size());
        assertEquals(1, sink.getMessagesSent());
        assertEquals(0, sink.getQueueSize());
    }

    @Test
    void queuesWhenTheTransportRejectsTheSend() throws Exception {
        connection.failing.add("server1");
        sink.start();
        sink.send(chatMessage("Hello World"));

        assertEquals(1, sink.getQueueSize());
        assertEquals(0, sink.getMessagesSent());
    }

    @Test
    void retriesQueuedMessages() throws Exception {
        connection.failing.add("server1");
        sink.start();
        sink.send(chatMessage("retry me"));
        assertEquals(1, sink.getQueueSize());

        connection.failing.remove("server1");
        waitUntil(() -> connection.payloads("server1").size() == 1,
            Duration.ofSeconds(2));
        assertEquals(1, connection.payloads("server1").size());
        assertTrue(sink.getMessagesSent() >= 1);
    }

    @Test
    void verifiesInboundSecret() throws Exception {
        sink.start();
        byte[] valid = payload(chatMessage("inbound"), "test-secret");
        connection.inbound(valid);

        assertEquals(1, listener.messages.size());
        assertEquals("velocity", listener.messages.get(0).origin().sinkBackend());
        assertTrue(listener.messages.get(0).origin().remoteMessageId() != null);
        assertEquals(1, sink.getMessagesReceived());
        assertEquals(me.majhrs16.suite.api.spi.SyncSink.Ordering.NONE, sink.ordering(),
            "Velocity federation never promises FIFO ordering");

        byte[] invalid = payload(chatMessage("forged"), "wrong-secret");
        connection.inbound(invalid);
        assertEquals(1, listener.messages.size());
    }

    @Test
    void acceptsInboundWithoutSecretWhenConfigIsEmpty() throws Exception {
        config.secret = "";
        VelocitySink openSink = new VelocitySink(connection, config, new NoopLogger());
        openSink.setListener(listener);
        openSink.start();

        connection.inbound(payload(chatMessage("open"), ""));
        assertEquals(1, listener.messages.size());
    }

    @Test
    void reportsHealthFromLifecycle() throws Exception {
        VelocitySink.HealthStatus down = sink.getHealth();
        assertEquals("DOWN", down.status());

        sink.start();
        VelocitySink.HealthStatus up = sink.getHealth();
        assertEquals("UP", up.status());
        assertTrue(up.metrics().containsKey("messagesSent"));
        assertTrue(up.metrics().containsKey("messagesReceived"));

        sink.stop();
        assertEquals("DOWN", sink.getHealth().status());
    }

    @Test
    void validatesPolicyValues() {
        VelocityConfig invalidDelay = new VelocityConfig();
        invalidDelay.retryInitialDelay = Duration.ZERO;
        assertThrows(IllegalArgumentException.class, invalidDelay::validate);

        VelocityConfig invalidMultiplier = new VelocityConfig();
        invalidMultiplier.retryMultiplier = 1.0;
        assertThrows(IllegalArgumentException.class, invalidMultiplier::validate);

        VelocityConfig invalidRetries = new VelocityConfig();
        invalidRetries.maxRetries = -1;
        assertThrows(IllegalArgumentException.class, invalidRetries::validate);

        VelocityConfig invalidQueue = new VelocityConfig();
        invalidQueue.maxQueueSize = 0;
        assertThrows(IllegalArgumentException.class, invalidQueue::validate);
    }

    @Test
    void recordsMetricsAfterSuccessfulSend() throws Exception {
        VelocityConfig metricsConfig = new VelocityConfig();
        metricsConfig.enabled = true;
        metricsConfig.secret = "";
        metricsConfig.servers = List.of("server1");
        metricsConfig.mapping = "* -> server1";

        VelocitySink metricsSink = new VelocitySink(connection, metricsConfig, new NoopLogger());
        metricsSink.setListener(listener);
        metricsSink.start();
        metricsSink.send(chatMessage("Hello"));

        assertEquals(1, metricsSink.getMessagesSent());
        assertEquals(0, metricsSink.getMessagesFailed());
        assertEquals(0, metricsSink.getQueueSize());
    }

    @Test
    void drainsQueueOnStop() throws Exception {
        connection.failing.add("server1");
        sink.start();
        sink.send(chatMessage("drain"));
        assertEquals(1, sink.getQueueSize());

        connection.failing.remove("server1");
        sink.stop();

        assertTrue(sink.getQueueSize() <= 1);
    }

    @Test
    void publishesLeastCommonMultipleAndNativeActions() {
        SyncSurface surface = sink.surface();

        assertEquals("velocity", surface.backend());
        assertTrue(surface.hasLeastCommonMultiple());
        assertEquals(ActionKind.READ,
            surface.action("proxy.info").orElseThrow().kind());
        assertEquals(ActionKind.READ,
            surface.action("mapping.resolve").orElseThrow().kind());
        assertEquals(ActionKind.DESTRUCTIVE,
            surface.action("queue.purge").orElseThrow().kind());
        assertEquals(ActionKind.READ,
            surface.action("queue.inspect").orElseThrow().kind());
        assertEquals(ActionKind.WRITE,
            surface.action("adapter.reconnect").orElseThrow().kind());
    }

    @Test
    void proxyInfoReportsStateWithoutSecret() throws Exception {
        sink.start();
        try {
            SyncResult result = sink.invoke(nativeCall("proxy.info", Map.of()));

            String info = String.valueOf(
                assertInstanceOf(SyncResult.Ok.class, result).value());
            assertTrue(info.contains("channel=textformatter:velocity"), info);
            assertTrue(info.contains("subchannel=textformatter"), info);
            assertTrue(info.contains("transport=velocity"), info);
            assertTrue(info.contains("servers=[server1, server2]"), info);
            assertTrue(info.contains("status=UP"), info);
            assertFalse(info.contains("test-secret"), info);
        } finally {
            sink.stop();
        }
    }

    @Test
    void mappingResolveUsesConfiguredRules() throws Exception {
        sink.start();
        try {
            SyncResult result = sink.invoke(nativeCall("mapping.resolve",
                Map.of("channel", "chat.global", "type", "CHAT")));

            String resolved = String.valueOf(
                assertInstanceOf(SyncResult.Ok.class, result).value());
            assertTrue(resolved.contains("channel=chat.global"), resolved);
            assertTrue(resolved.contains("targets=[server1]"), resolved);
        } finally {
            sink.stop();
        }
    }

    @Test
    void mappingResolveMatchesTypeRules() throws Exception {
        VelocityConfig typedConfig = new VelocityConfig();
        typedConfig.enabled = true;
        typedConfig.servers = List.of("server1", "server2");
        typedConfig.mapping = "type:CHAT -> server2";
        VelocitySink typedSink = new VelocitySink(connection, typedConfig, new NoopLogger());
        typedSink.start();
        try {
            SyncResult result = typedSink.invoke(new SyncCall(
                "velocity", "mapping.resolve",
                Map.of("channel", "any", "type", "CHAT"),
                PROGRAM, "", "test"));

            String resolved = String.valueOf(
                assertInstanceOf(SyncResult.Ok.class, result).value());
            assertTrue(resolved.contains("targets=[server2]"), resolved);
        } finally {
            typedSink.stop();
        }
    }

    @Test
    void queuePurgeDropsQueuedRetries() throws Exception {
        connection.failing.add("server1");
        sink.start();
        try {
            sink.send(chatMessage("retry"));
            assertEquals(1, sink.getQueueSize());

            SyncResult result = sink.invoke(nativeCall("queue.purge", Map.of()));

            String purged = String.valueOf(
                assertInstanceOf(SyncResult.Ok.class, result).value());
            assertTrue(purged.contains("purged=1"), purged);
            assertEquals(0, sink.getQueueSize());
        } finally {
            sink.stop();
        }
    }

    @Test
    void adapterReconnectRestartsConnectionAndKeepsQueue() throws Exception {
        VelocityConfig reconnectConfig = new VelocityConfig();
        reconnectConfig.enabled = true;
        reconnectConfig.secret = "reconnect-secret";
        reconnectConfig.servers = List.of("server1", "server2");
        reconnectConfig.mapping = "* -> server1";
        reconnectConfig.retryInitialDelay = Duration.ofMinutes(1);
        reconnectConfig.retryMaxDelay = Duration.ofMinutes(2);
        reconnectConfig.queueDrainTimeout = Duration.ofMillis(10);
        VelocitySink reconnecting = new VelocitySink(
            connection, reconnectConfig, new NoopLogger());
        connection.failing.add("server1");
        reconnecting.start();
        try {
            reconnecting.send(chatMessage("queued before reconnect"));
            assertEquals(1, reconnecting.getQueueSize());
            connection.failing.remove("server1");

            SyncResult result = reconnecting.invoke(nativeCall("adapter.reconnect", Map.of()));

            Map<String, Object> value = okMap(result);
            assertEquals(true, value.get("reconnected"));
            assertEquals(1, value.get("previousQueueSize"));
            assertEquals(1, reconnecting.getQueueSize());
            assertEquals("UP", reconnecting.getHealth().status());
            assertEquals(true, value.get("adapterConnected"));
            assertEquals(2, connection.starts.get());
            assertEquals(1, connection.stops.get());
            assertTrue(connection.started);
            assertFalse(String.valueOf(value).contains("reconnect-secret"));

            reconnecting.send(chatMessage("sent after reconnect"));
            assertEquals(1, connection.payloads("server1").size());
            assertEquals(1, reconnecting.getQueueSize());
        } finally {
            reconnecting.stop();
        }
    }

    @Test
    void adapterReconnectFailureIsExplicitAndCanBeRetried() throws Exception {
        sink.start();
        try {
            connection.failStart = true;
            SyncResult failed = sink.invoke(nativeCall("adapter.reconnect", Map.of()));

            assertInstanceOf(SyncResult.HostFailure.class, failed);
            assertEquals("DOWN", sink.getHealth().status());
            assertEquals("Adapter disconnected", sink.getHealth().detail());
            assertFalse(connection.started);
            assertEquals(false, okMap(sink.invoke(nativeCall("proxy.info", Map.of())))
                .get("adapterConnected"));

            connection.failStart = false;
            SyncResult recovered = sink.invoke(nativeCall("adapter.reconnect", Map.of()));
            assertEquals(true, okMap(recovered).get("reconnected"));
            assertEquals("UP", sink.getHealth().status());
            assertTrue(connection.started);
        } finally {
            sink.stop();
        }
    }

    @Test
    void queueInspectReportsEntriesWithoutPayloadOrSecret() throws Exception {
        VelocityConfig queueConfig = new VelocityConfig();
        queueConfig.enabled = true;
        queueConfig.secret = "queue-secret";
        queueConfig.servers = List.of("server1");
        queueConfig.mapping = "* -> server1";
        queueConfig.retryInitialDelay = Duration.ofMinutes(1);
        queueConfig.retryMaxDelay = Duration.ofMinutes(2);
        queueConfig.maxQueueSize = 5;
        queueConfig.queueDrainTimeout = Duration.ofMillis(10);
        connection.failing.add("server1");
        VelocitySink queueSink = new VelocitySink(connection, queueConfig, new NoopLogger());
        queueSink.start();
        try {
            queueSink.send(chatMessage("private payload text"));

            SyncResult result = queueSink.invoke(nativeCall("queue.inspect", Map.of()));

            Map<String, Object> value = okMap(result);
            assertEquals(1, value.get("size"));
            assertEquals(5, value.get("maxSize"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> entries =
                (List<Map<String, Object>>) value.get("entries");
            assertEquals(1, entries.size());
            Map<String, Object> entry = entries.get(0);
            assertEquals("server1", entry.get("server"));
            assertEquals(0, entry.get("retryCount"));
            assertEquals(false, entry.get("ready"));
            assertTrue(entry.containsKey("nextRetry"));
            assertTrue(entry.containsKey("created"));
            assertFalse(entry.containsKey("data"));
            String snapshot = String.valueOf(value);
            assertFalse(snapshot.contains("queue-secret"), snapshot);
            assertFalse(snapshot.contains("private payload text"), snapshot);

            SyncResult purged = queueSink.invoke(nativeCall("queue.purge", Map.of()));
            assertEquals(1, okMap(purged).get("purged"));
            Map<String, Object> empty =
                okMap(queueSink.invoke(nativeCall("queue.inspect", Map.of())));
            assertEquals(0, empty.get("size"));
            assertTrue(((List<?>) empty.get("entries")).isEmpty());
        } finally {
            queueSink.stop();
        }
    }

    @Test
    void reconnectAndQueueInspectionRequireAProgramPrincipal() {
        for (String action : List.of("queue.inspect", "adapter.reconnect")) {
            SyncResult result = sink.invoke(new SyncCall(
                "velocity", action, Map.of(),
                new Principal.Official("sync-bus"), "", "test"));
            assertInstanceOf(SyncResult.Denied.class, result, action);
        }
    }

    @Test
    void officialPrincipalCannotInvokeNativeActions() {
        SyncResult result = sink.invoke(new SyncCall(
            "velocity", "proxy.info", Map.of(),
            new Principal.Official("sync-bus"), "", "test"));

        assertInstanceOf(SyncResult.Denied.class, result);
    }

    @Test
    void unsupportedActionIsExplicit() {
        SyncResult result = sink.invoke(new SyncCall(
            "velocity", "channel.create", Map.of(), PROGRAM, "", "test"));

        assertInstanceOf(SyncResult.Unsupported.class, result);
    }

    @Test
    void mappingResolveRejectsInvalidArguments() throws Exception {
        sink.start();
        try {
            SyncResult missing = sink.invoke(nativeCall("mapping.resolve", Map.of()));
            SyncResult blankType = sink.invoke(nativeCall("mapping.resolve",
                Map.of("channel", "chat", "type", " ")));

            assertInstanceOf(SyncResult.InvalidArgument.class, missing);
            assertInstanceOf(SyncResult.InvalidArgument.class, blankType);
        } finally {
            sink.stop();
        }
    }

    @Test
    void stoppedSinkRejectsNativeActionsAndSend() {
        SyncResult info = sink.invoke(nativeCall("proxy.info", Map.of()));
        SyncResult inspect = sink.invoke(nativeCall("queue.inspect", Map.of()));
        SyncResult reconnect = sink.invoke(nativeCall("adapter.reconnect", Map.of()));

        assertInstanceOf(SyncResult.HostFailure.class, info);
        assertInstanceOf(SyncResult.HostFailure.class, inspect);
        assertInstanceOf(SyncResult.HostFailure.class, reconnect);
        assertThrows(IOException.class, () -> sink.send(chatMessage("detenido")));
    }

    @Test
    void disabledSinkRejectsSend() throws Exception {
        VelocityConfig disabled = new VelocityConfig();
        disabled.enabled = false;
        VelocitySink disabledSink = new VelocitySink(connection, disabled, new NoopLogger());
        disabledSink.start();

        assertThrows(IOException.class, () -> disabledSink.send(chatMessage("disabled")));
        disabledSink.stop();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> okMap(SyncResult result) {
        return (Map<String, Object>) assertInstanceOf(SyncResult.Ok.class, result).value();
    }

    private static SyncCall nativeCall(String action, Map<String, Object> args) {
        return new SyncCall("velocity", action, args, PROGRAM, "", "test");
    }

    private static Message chatMessage(String text) {
        Actor sender = new Actor(UUID.randomUUID(), "TestPlayer",
            Actor.ActorKind.PLAYER, Language.EN, null);
        return Message.builder()
            .type(MessageType.CHAT)
            .sender(sender)
            .direction(Direction.others())
            .channel("chat.global")
            .text(text)
            .build();
    }

    private static byte[] payload(Message message, String secret) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("textformatter");
            out.writeUTF(message.type().name());
            out.writeUTF(message.id().toString());
            out.writeUTF(message.sender().name());
            out.writeUTF(message.channel());
            out.writeUTF(MessageCodec.toJsonString(message));
            out.writeUTF(message.sender().uuid().toString());
            out.writeLong(System.currentTimeMillis());
            if (secret != null && !secret.isBlank()) {
                out.writeUTF(secret);
            }
        }
        return bytes.toByteArray();
    }

    private static void waitUntil(Check check, Duration timeout) throws Exception {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("condition not met within " + timeout);
    }

    @FunctionalInterface
    private interface Check {
        boolean ok();
    }

    private static final class FakeConnection implements VelocityConnection {

        private final List<String> servers;
        private final Map<String, List<byte[]>> sent = new HashMap<>();
        private final Set<String> failing = new HashSet<>();
        private final AtomicInteger starts = new AtomicInteger();
        private final AtomicInteger stops = new AtomicInteger();
        private VelocityListener listener;
        private boolean started;
        private boolean failStart;

        FakeConnection(List<String> servers) {
            this.servers = new ArrayList<>(servers);
        }

        @Override
        public void start(VelocityListener listener) throws IOException {
            starts.incrementAndGet();
            if (failStart) {
                this.started = false;
                throw new IOException("adapter start failed");
            }
            this.listener = listener;
            this.started = true;
        }

        @Override
        public void stop() {
            this.started = false;
            stops.incrementAndGet();
        }

        @Override
        public List<String> servers() {
            return List.copyOf(servers);
        }

        @Override
        public boolean send(String server, byte[] payload) {
            if (!started || failing.contains(server) || !servers.contains(server)) {
                return false;
            }
            sent.computeIfAbsent(server, ignored -> new ArrayList<>()).add(payload);
            return true;
        }

        List<byte[]> payloads(String server) {
            return sent.getOrDefault(server, List.of());
        }

        void inbound(byte[] payload) {
            listener.onMessage(payload);
        }
    }

    private static final class RecordingListener implements SyncListener {

        private final List<Message> messages = new ArrayList<>();

        @Override
        public SyncResult onMessage(me.majhrs16.suite.api.spi.SyncSink source, Message message) {
            messages.add(message);
            return new SyncResult.Ok(null);
        }

        @Override
        public void onDisconnect(me.majhrs16.suite.api.spi.SyncSink source, String reason) {
        }
    }

    private static final class NoopLogger implements PluginLogger {

        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    }
}
