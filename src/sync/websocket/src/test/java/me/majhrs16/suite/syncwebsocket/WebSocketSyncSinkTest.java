package me.majhrs16.suite.syncwebsocket;

import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.spi.SuiteLogger;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.sync.ActionKind;
import me.majhrs16.suite.api.sync.Principal;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;
import me.majhrs16.suite.transport.MessageCodec;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebSocketSyncSinkTest {

    private static final SuiteLogger LOGGER = new SuiteLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable failure) { }
        @Override public void debug(String message, Object... args) { }
    };

    private static final Principal PROGRAM =
        new Principal.Program("0123456789abcdef".repeat(4));

    private static SyncCall nativeCall(String action, Map<String, Object> args) {
        return new SyncCall("websocket", action, args, PROGRAM, "", "test");
    }

    private static Message message(String text) {
        return Message.builder()
            .sender(Actor.unknown("Steve"))
            .direction(Direction.others())
            .type(MessageType.CHAT)
            .text(text)
            .channel("chat")
            .build();
    }

    private static WebSocketSyncSink started() throws IOException {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret", LOGGER);
        sink.start();
        return sink;
    }

    private static TestClient connect(WebSocketSyncSink sink, String path) throws Exception {
        TestClient client = new TestClient(URI.create(
            "ws://127.0.0.1:" + sink.boundPort() + path + "?token=secret"));
        assertTrue(client.connectBlocking(5, TimeUnit.SECONDS), "client did not connect");
        assertTrue(client.open.await(5, TimeUnit.SECONDS), "client did not open");
        return client;
    }

    private static void subscribe(TestClient client, String path) throws Exception {
        client.send("{\"action\":\"subscribe\",\"path\":\"" + path + "\"}");
        assertTrue(client.subscribed.await(5, TimeUnit.SECONDS),
            "client did not subscribe to " + path);
        client.messages.clear();
    }

    private static void close(TestClient client) throws Exception {
        client.closeBlocking();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> okMap(SyncResult result) {
        return (Map<String, Object>) assertInstanceOf(SyncResult.Ok.class, result).value();
    }

    @SuppressWarnings("unchecked")
    private static List<String> connectionIds(WebSocketSyncSink sink) {
        return (List<String>) okMap(sink.invoke(
            nativeCall("client.info", Map.of()))).get("connectionIds");
    }

    private static void awaitClientCount(WebSocketSyncSink sink, int expected)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (sink.getClientCount() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(expected, sink.getClientCount());
    }

    @Test
    void secretsAreStoredAsCharBuffersAndClearedOnClose() throws Exception {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret-token", LOGGER);

        java.lang.reflect.Field tokenField = WebSocketSyncSink.class.getDeclaredField("authToken");
        assertEquals(me.majhrs16.suite.api.security.Secret.class, tokenField.getType());
        tokenField.setAccessible(true);
        me.majhrs16.suite.api.security.Secret token =
            (me.majhrs16.suite.api.security.Secret) tokenField.get(sink);
        assertTrue(token.matches("secret-token"));

        sink.close();

        assertFalse(token.isPresent());
        assertThrows(IOException.class, sink::start);
    }

    @Test
    void publishesLeastCommonMultipleAndNativeActions() {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret", LOGGER);
        try {
            SyncSurface surface = sink.surface();

            assertEquals("websocket", surface.backend());
            assertTrue(surface.hasLeastCommonMultiple());
            assertEquals(ActionKind.WRITE,
                surface.action("path.broadcast").orElseThrow().kind());
            assertEquals(ActionKind.READ,
                surface.action("client.info").orElseThrow().kind());
            assertEquals(ActionKind.WRITE,
                surface.action("client.close").orElseThrow().kind());
            assertEquals(ActionKind.WRITE,
                surface.action("client.subscribe").orElseThrow().kind());
            assertEquals(ActionKind.WRITE,
                surface.action("client.unsubscribe").orElseThrow().kind());
        } finally {
            sink.stop();
        }
    }

    @Test
    void pathBroadcastReachesSubscribers() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient client = connect(sink, "/ws/chat");
        try {
            subscribe(client, "/ws/chat");

            SyncResult result = sink.invoke(nativeCall("path.broadcast", Map.of(
                "path", "/ws/chat",
                "payload", Map.of("event", "deploy", "id", 7))));

            SyncResult.Ok ok = assertInstanceOf(SyncResult.Ok.class, result);
            Map<?, ?> value = (Map<?, ?>) ok.value();
            assertEquals("/ws/chat", value.get("path"));
            assertEquals(1, value.get("delivered"));

            String received = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(received != null, "client did not receive the broadcast");
            assertTrue(received.contains("\"type\":\"broadcast\""), received);
            assertTrue(received.contains("\"path\":\"/ws/chat\""), received);
            assertTrue(received.contains("\"event\":\"deploy\""), received);
            assertTrue(received.contains("\"id\":7"), received);
        } finally {
            close(client);
            sink.stop();
        }
    }

    @Test
    void clientInfoReportsCountersWithoutSecrets() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient client = connect(sink, "/ws/chat");
        try {
            subscribe(client, "/ws/chat");

            SyncResult all = sink.invoke(nativeCall("client.info", Map.of()));
            SyncResult one = sink.invoke(nativeCall("client.info", Map.of("path", "/ws/chat")));

            String summary = String.valueOf(assertInstanceOf(SyncResult.Ok.class, all).value());
            String single = String.valueOf(assertInstanceOf(SyncResult.Ok.class, one).value());
            assertTrue(summary.contains("clients=1"), summary);
            assertTrue(summary.contains("connectionIds=[client-1]"), summary);
            assertTrue(summary.contains("/ws/chat=1"), summary);
            assertTrue(single.contains("path=/ws/chat"), single);
            assertTrue(single.contains("subscribers=1"), single);
            assertFalse(summary.contains("secret"), summary);
            assertFalse(summary.contains("127.0.0.1"), summary);
        } finally {
            close(client);
            sink.stop();
        }
    }

    @Test
    void inboundMessageCarriesReconstructedOriginAndNackIsExplicit() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient client = connect(sink, "/ws/chat");
        AtomicReference<Message> received = new AtomicReference<>();
        sink.setListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                received.set(message);
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });
        try {
            Message outbound = message("inbound");
            com.google.gson.JsonObject frame = new com.google.gson.JsonObject();
            frame.addProperty("action", "message");
            frame.addProperty("message", MessageCodec.toJson(outbound).toString());
            client.send(frame.toString());
            long deadline = System.currentTimeMillis() + 5_000;
            while (received.get() == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(received.get() != null, "listener did not receive inbound message");
            assertEquals("websocket", received.get().origin().sinkBackend());
            assertEquals(outbound.id(), received.get().origin().remoteMessageId());

            sink.setListener(new SyncListener() {
                @Override public SyncResult onMessage(SyncConnector source, Message message) {
                    return new SyncResult.HostFailure("local backend absent");
                }
                @Override public void onDisconnect(SyncConnector source, String reason) { }
            });
            client.send(frame.toString());
            String rejection = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(rejection != null && rejection.contains("Inbound message rejected"),
                "NACK must be returned explicitly: " + rejection);
        } finally {
            close(client);
            sink.stop();
        }
    }

    @Test
    void sendRoutesChatMessagesToChatSubscribers() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient client = connect(sink, "/ws/chat");
        try {
            subscribe(client, "/ws/chat");

            sink.send(message("hola"));

            String received = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(received != null, "client did not receive the message");
            assertTrue(received.contains("\"texts\":[\"hola\"]"), received);
        } finally {
            close(client);
            sink.stop();
        }
    }

    @Test
    void officialPrincipalCannotInvokeNativeActions() {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret", LOGGER);
        try {
            for (String action : List.of(
                    "path.broadcast", "client.close",
                    "client.subscribe", "client.unsubscribe")) {
                SyncResult result = sink.invoke(new SyncCall(
                    "websocket", action, Map.of(),
                    new Principal.Official("sync-bus"), "", "test"));
                assertInstanceOf(SyncResult.Denied.class, result, action);
            }
        } finally {
            sink.stop();
        }
    }

    @Test
    void unsupportedActionIsExplicit() {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret", LOGGER);
        try {
            SyncResult result = sink.invoke(nativeCall("channel.create", Map.of()));

            assertInstanceOf(SyncResult.Unsupported.class, result);
        } finally {
            sink.stop();
        }
    }

    @Test
    void invalidArgumentsAreRejectedWithoutNetwork() throws Exception {
        WebSocketSyncSink sink = started();
        try {
            SyncResult missingPath = sink.invoke(nativeCall(
                "path.broadcast", Map.of("payload", Map.of())));
            SyncResult blankPath = sink.invoke(nativeCall(
                "path.broadcast", Map.of("path", " ", "payload", Map.of())));
            SyncResult logsPath = sink.invoke(nativeCall(
                "path.broadcast", Map.of("path", "/ws/logs", "payload", Map.of())));
            SyncResult missingPayload = sink.invoke(nativeCall(
                "path.broadcast", Map.of("path", "/ws/chat")));
            SyncResult wrongPayload = sink.invoke(nativeCall(
                "path.broadcast", Map.of("path", "/ws/chat", "payload", "text")));
            SyncResult unsupportedValue = sink.invoke(nativeCall(
                "path.broadcast", Map.of(
                    "path", "/ws/chat",
                    "payload", Map.of("bad", new Object()))));
            SyncResult invalidInfo = sink.invoke(nativeCall(
                "client.info", Map.of("path", "/nope")));

            assertInstanceOf(SyncResult.InvalidArgument.class, missingPath);
            assertInstanceOf(SyncResult.InvalidArgument.class, blankPath);
            assertInstanceOf(SyncResult.InvalidArgument.class, logsPath);
            assertInstanceOf(SyncResult.InvalidArgument.class, missingPayload);
            assertInstanceOf(SyncResult.InvalidArgument.class, wrongPayload);
            assertInstanceOf(SyncResult.InvalidArgument.class, unsupportedValue);
            assertInstanceOf(SyncResult.InvalidArgument.class, invalidInfo);
        } finally {
            sink.stop();
        }
    }

    @Test
    void stoppedSinkRejectsNativeActionsAndSend() {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, "secret", LOGGER);

        SyncResult broadcast = sink.invoke(nativeCall(
            "path.broadcast", Map.of("path", "/ws/chat", "payload", Map.of())));
        SyncResult info = sink.invoke(nativeCall("client.info", Map.of()));
        SyncResult close = sink.invoke(nativeCall(
            "client.close", Map.of("client", "client-1")));
        SyncResult subscribe = sink.invoke(nativeCall(
            "client.subscribe", Map.of("client", "client-1", "path", "/ws/chat")));
        SyncResult unsubscribe = sink.invoke(nativeCall(
            "client.unsubscribe", Map.of("client", "client-1", "path", "/ws/chat")));

        assertInstanceOf(SyncResult.HostFailure.class, broadcast);
        assertInstanceOf(SyncResult.HostFailure.class, info);
        assertInstanceOf(SyncResult.HostFailure.class, close);
        assertInstanceOf(SyncResult.HostFailure.class, subscribe);
        assertInstanceOf(SyncResult.HostFailure.class, unsubscribe);
        assertThrows(IOException.class, () -> sink.send(message("detenido")));
    }

    @Test
    void missingTokenFailsStartExplicitly() {
        WebSocketSyncSink sink = new WebSocketSyncSink(0, " ", LOGGER);

        assertThrows(IOException.class, sink::start);
        assertFalse(sink.isRunning());
    }

    @Test
    void restartsAfterStop() throws Exception {
        WebSocketSyncSink sink = started();
        try {
            int firstPort = sink.boundPort();
            assertTrue(firstPort > 0);

            sink.stop();
            assertFalse(sink.isRunning());

            sink.start();

            assertTrue(sink.isRunning());
            assertTrue(sink.boundPort() > 0);
        } finally {
            sink.stop();
        }
    }

    @Test
    void clientCloseClosesOnlySelectedConnection() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient first = connect(sink, "/ws/chat");
        TestClient second = null;
        try {
            awaitClientCount(sink, 1);
            String firstId = connectionIds(sink).get(0);

            second = connect(sink, "/ws/chat");
            subscribe(first, "/ws/chat");
            subscribe(second, "/ws/chat");
            awaitClientCount(sink, 2);
            List<String> ids = connectionIds(sink);
            assertEquals(2, ids.size());
            assertEquals(firstId, ids.get(0));
            String secondId = ids.get(1);
            assertFalse(firstId.equals(secondId));

            SyncResult result = sink.invoke(nativeCall("client.close", Map.of(
                "client", secondId, "reason", "kick")));

            Map<String, Object> value = okMap(result);
            assertEquals(secondId, value.get("client"));
            assertEquals(true, value.get("closed"));
            assertTrue(second.closed.await(5, TimeUnit.SECONDS),
                "selected client did not close");
            assertEquals(1L, first.closed.getCount());
            assertEquals(1000, second.closeCode);
            assertEquals("kick", second.closeReason);
            awaitClientCount(sink, 1);
            assertEquals(List.of(firstId), connectionIds(sink));

            SyncResult broadcast = sink.invoke(nativeCall("path.broadcast", Map.of(
                "path", "/ws/chat", "payload", Map.of("event", "still"))));
            assertEquals(1, okMap(broadcast).get("delivered"));
            String received = first.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(received != null, "remaining client did not receive broadcast");
            assertTrue(received.contains("\"event\":\"still\""), received);
        } finally {
            if (second != null) {
                try {
                    close(second);
                } catch (Exception ignored) {
                }
            }
            close(first);
            sink.stop();
        }
    }

    @Test
    void clientSubscriptionCanBeManagedRemotely() throws Exception {
        WebSocketSyncSink sink = started();
        TestClient client = connect(sink, "/ws/chat");
        try {
            awaitClientCount(sink, 1);
            String id = connectionIds(sink).get(0);

            SyncResult subscribed = sink.invoke(nativeCall("client.subscribe", Map.of(
                "client", id, "path", "/ws/events")));
            Map<String, Object> subValue = okMap(subscribed);
            assertEquals(true, subValue.get("subscribed"));
            assertEquals(true, subValue.get("changed"));
            String notice = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(notice != null && notice.contains("\"type\":\"subscribed\""),
                String.valueOf(notice));
            assertEquals(1, sink.getSubscriptionCount("/ws/events"));

            SyncResult broadcast = sink.invoke(nativeCall("path.broadcast", Map.of(
                "path", "/ws/events", "payload", Map.of("event", "join"))));
            assertEquals(1, okMap(broadcast).get("delivered"));
            String received = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(received != null && received.contains("\"event\":\"join\""),
                String.valueOf(received));

            SyncResult repeated = sink.invoke(nativeCall("client.subscribe", Map.of(
                "client", id, "path", "/ws/events")));
            assertEquals(false, okMap(repeated).get("changed"));

            SyncResult unsubscribed = sink.invoke(nativeCall("client.unsubscribe", Map.of(
                "client", id, "path", "/ws/events")));
            Map<String, Object> unsubValue = okMap(unsubscribed);
            assertEquals(false, unsubValue.get("subscribed"));
            assertEquals(true, unsubValue.get("changed"));
            String unsubNotice = client.messages.poll(5, TimeUnit.SECONDS);
            assertTrue(unsubNotice != null
                    && unsubNotice.contains("\"type\":\"unsubscribed\""),
                String.valueOf(unsubNotice));
            assertEquals(0, sink.getSubscriptionCount("/ws/events"));

            SyncResult after = sink.invoke(nativeCall("path.broadcast", Map.of(
                "path", "/ws/events", "payload", Map.of("event", "ignored"))));
            assertEquals(0, okMap(after).get("delivered"));
        } finally {
            close(client);
            sink.stop();
        }
    }

    @Test
    void clientManagementRejectsInvalidArgumentsAndUnknownClients() throws Exception {
        WebSocketSyncSink sink = started();
        try {
            List<SyncCall> invalid = List.of(
                nativeCall("client.close", Map.of()),
                nativeCall("client.close", Map.of("client", " ")),
                nativeCall("client.close", Map.of(
                    "client", "client-1", "reason", "x".repeat(124))),
                nativeCall("client.close", Map.of(
                    "client", "client-1", "reason", 1)),
                nativeCall("client.subscribe", Map.of("client", "client-1")),
                nativeCall("client.subscribe", Map.of(
                    "client", "client-1", "path", "/nope")),
                nativeCall("client.unsubscribe", Map.of(
                    "client", "", "path", "/ws/chat")));
            for (SyncCall call : invalid) {
                assertInstanceOf(SyncResult.InvalidArgument.class,
                    sink.invoke(call), call.toString());
            }

            assertInstanceOf(SyncResult.NotFound.class, sink.invoke(nativeCall(
                "client.close", Map.of("client", "client-999"))));
            assertInstanceOf(SyncResult.NotFound.class, sink.invoke(nativeCall(
                "client.subscribe", Map.of(
                    "client", "client-999", "path", "/ws/chat"))));
            assertInstanceOf(SyncResult.NotFound.class, sink.invoke(nativeCall(
                "client.unsubscribe", Map.of(
                    "client", "client-999", "path", "/ws/chat"))));
        } finally {
            sink.stop();
        }
    }

    private static final class TestClient extends WebSocketClient {

        private final CountDownLatch open = new CountDownLatch(1);
        private final CountDownLatch subscribed = new CountDownLatch(1);
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile int closeCode;
        private volatile String closeReason;

        private TestClient(URI uri) {
            super(uri);
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            open.countDown();
        }

        @Override
        public void onMessage(String message) {
            messages.add(message);
            if (message.contains("\"type\":\"subscribed\"")) {
                subscribed.countDown();
            }
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            closeCode = code;
            closeReason = reason;
            closed.countDown();
        }

        @Override
        public void onError(Exception ex) {
        }
    }
}
