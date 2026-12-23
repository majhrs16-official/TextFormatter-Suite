package me.majhrs16.suite.syncbus;

import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageOrigin;
import me.majhrs16.suite.api.pipeline.DeliveryEnvelope;
import me.majhrs16.suite.api.pipeline.ParallelMode;
import me.majhrs16.suite.api.spi.SuiteLogger;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.sync.SyncResult;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultSyncBusIngressTest {

    private static final SuiteLogger LOGGER = new SuiteLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable failure) { }
        @Override public void debug(String message, Object... args) { }
    };

    private DefaultSyncBus bus;

    @AfterEach
    void tearDown() {
        if (bus != null) {
            bus.stop();
        }
    }

    @Test
    void missingOriginIsRejectedBeforeListener() throws Exception {
        InboundSink sink = new InboundSink("discord");
        AtomicInteger calls = new AtomicInteger();
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                calls.incrementAndGet();
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });

        SyncResult result = sink.deliverInbound(Message.builder().text("local").build());

        assertFalse(result.isOk());
        assertEquals(0, calls.get());
    }

    @Test
    void originBackendMustMatchTheReceivingSink() throws Exception {
        InboundSink sink = new InboundSink("discord");
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });

        Message spoofed = Message.builder()
                .text("hello")
                .origin(new MessageOrigin("telegram", UUID.randomUUID(), null))
                .build();

        assertFalse(sink.deliverInbound(spoofed).isOk());
    }

    @Test
    void noInboundListenerFailsExplicitlyInsteadOfAck() throws Exception {
        InboundSink sink = new InboundSink("discord");
        DefaultSyncBus current = start(sink);

        Message inbound = inbound("discord", UUID.randomUUID(), "world",
                Message.builder().text("hello"));

        SyncResult result = sink.deliverInbound(inbound);

        assertFalse(result.isOk());
    }

    @Test
    void dedupUsesOriginIdentityAndTargetWorldInsteadOfLocalMessageId() throws Exception {
        InboundSink sink = new InboundSink("velocity");
        AtomicInteger calls = new AtomicInteger();
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                calls.incrementAndGet();
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });
        UUID remote = UUID.randomUUID();
        UUID localId = UUID.randomUUID();

        Message first = inbound("velocity", remote, "world_nether",
                Message.builder().id(localId).text("hello"));
        Message duplicate = inbound("velocity", remote, "world_nether",
                Message.builder().id(UUID.randomUUID()).text("hello"));
        Message otherWorld = inbound("velocity", remote, "world_end",
                Message.builder().id(localId).text("hello"));

        assertTrue(sink.deliverInbound(first).isOk());
        SyncResult duplicateResult = sink.deliverInbound(duplicate);
        assertTrue(duplicateResult.isOk());
        assertTrue(String.valueOf(duplicateResult).contains("deduplicated"));
        assertTrue(sink.deliverInbound(otherWorld).isOk());

        assertEquals(2, calls.get(),
                "same origin/world duplicate must be suppressed while another world is delivered");
    }

    @Test
    void nackReleasesDedupSlotSoTheOriginCanRetry() throws Exception {
        InboundSink sink = new InboundSink("discord");
        AtomicInteger calls = new AtomicInteger();
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                return calls.incrementAndGet() == 1
                        ? new SyncResult.HostFailure("pipeline not ready")
                        : new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });
        UUID remote = UUID.randomUUID();
        Message inbound = inbound("discord", remote, "world", Message.builder().text("hello"));

        assertFalse(sink.deliverInbound(inbound).isOk());
        assertTrue(sink.deliverInbound(inbound).isOk());
        assertEquals(2, calls.get());
    }

    @Test
    void concurrentDuplicateIsNotAcknowledgedBeforeFirstDeliveryFinishes() throws Exception {
        InboundSink sink = new InboundSink("velocity");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return new SyncResult.HostFailure("interrupted while testing");
                }
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });
        UUID remote = UUID.randomUUID();
        Message inbound = inbound("velocity", remote, "world", Message.builder().text("hello"));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<SyncResult> first = executor.submit(() -> sink.deliverInbound(inbound));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            SyncResult concurrent = sink.deliverInbound(inbound);
            assertFalse(concurrent.isOk(),
                    "an in-flight duplicate must not be acknowledged before the original finishes");

            release.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS).isOk());
            SyncResult retry = sink.deliverInbound(inbound);
            assertTrue(retry.isOk());
            assertTrue(String.valueOf(retry).contains("deduplicated"));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void bestEffortSinkIsNotDeduplicated() throws Exception {
        InboundSink sink = new InboundSink("udp", SyncConnector.DeliverySemantics.BEST_EFFORT);
        AtomicInteger calls = new AtomicInteger();
        DefaultSyncBus current = start(sink);
        current.setInboundListener(new SyncListener() {
            @Override public SyncResult onMessage(SyncConnector source, Message message) {
                calls.incrementAndGet();
                return new SyncResult.Ok(null);
            }
            @Override public void onDisconnect(SyncConnector source, String reason) { }
        });
        UUID remote = UUID.randomUUID();

        assertTrue(sink.deliverInbound(
                inbound("udp", remote, "world", Message.builder().text("hello"))).isOk());
        assertTrue(sink.deliverInbound(
                inbound("udp", remote, "world", Message.builder().text("hello"))).isOk());

        assertEquals(2, calls.get());
    }

    @Test
    void directedDeliveryRejectsAnEmptyTargetList() throws Exception {
        DefaultSyncBus current = new DefaultSyncBus(LOGGER);
        bus = current;
        current.start();
        Message message = Message.builder().text("hello").build();

        assertThrows(IllegalArgumentException.class,
                () -> current.deliverTo(List.of(), new DeliveryEnvelope(message, List.of()),
                        ParallelMode.SEQUENTIAL));
        assertThrows(IllegalArgumentException.class,
                () -> current.sendTo(List.of(), message, ParallelMode.SEQUENTIAL));
    }

    private DefaultSyncBus start(InboundSink sink) throws Exception {
        DefaultSyncBus current = new DefaultSyncBus(LOGGER);
        bus = current;
        current.register(sink);
        current.start();
        return current;
    }

    private static Message inbound(String originBackend, UUID remoteMessageId,
                                   String world, Message.Builder builder) {
        return builder
                .direction(Direction.world(world))
                .origin(new MessageOrigin(originBackend, remoteMessageId, "survival"))
                .build();
    }

    private static final class InboundSink implements SyncConnector {
        private final String name;
        private final DeliverySemantics semantics;
        private volatile SyncListener listener;

        private InboundSink(String name) {
            this(name, DeliverySemantics.AT_LEAST_ONCE);
        }

        private InboundSink(String name, DeliverySemantics semantics) {
            this.name = name;
            this.semantics = semantics;
        }

        SyncResult deliverInbound(Message message) {
            return listener.onMessage(this, message);
        }

        @Override public String name() { return name; }
        @Override public DeliverySemantics deliverySemantics() { return semantics; }
        @Override public Ordering ordering() { return Ordering.NONE; }
        @Override public void start() { }
        @Override public void stop() { }
        @Override public void send(Message message) { }
        @Override public void setListener(SyncListener listener) { this.listener = listener; }
    }
}
