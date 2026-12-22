package me.majhrs16.suite.iflow.vm.engine.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;

/**
 * End-to-end routing tests of the {@code iflow-32} engine.
 *
 * <p>The {@code LATE} policy fixture reads {@code message.content} through the v3
 * {@code HOST} ABI and decides from the first byte: a text starting with
 * {@code b} is cancelled, a text starting with {@code d} emits a second
 * decision to exercise {@code DECISION_CONFLICT}, and anything else is
 * delivered. The decision therefore cannot come from a constant policy and
 * proves that the guest observed the host message for every unit. The ROM
 * contains the userspace event bus plus four policies subscribed to the same
 * event. The {@code EARLY} policy is registered last, so it only runs before
 * the two {@code NORMAL} policies if the bus orders by
 * {@code (runlevel, reg_order)}. The first {@code NORMAL} policy verifies the
 * inherited payload and the second one is subscribed to {@code EVENT_ANY} and
 * attempts an overlapping exact registration. The {@code LATE} policy verifies
 * the inherited payload and {@code cancelled} flag and emits the decision.
 * Every policy checks the frame {@code mident}/{@code event_seq} against its
 * activation arguments, so a cross-event frame leak fails the chain. The kernel
 * is booted once and reused, and the bus re-activates every subscriber for
 * each unit. Before each activation the kernel restores the policy segment and
 * clears its stack, so no unit inherits RAM from the previous one.</p>
 */
class Iflow32RouterTest {

    @TempDir
    Path temp;

    @Test
    void decidesFromTheMessageContentOfEachUnit() throws IOException {
        Path configDir = policyDir(temp.resolve("iflow-32"));
        Iflow32Router router = newRouter(configDir);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            Actor emitter = Actor.unknown("emitter");
            Actor recipient = Actor.unknown("recipient");

            Message blocked = message(emitter, "block this");
            RouteOutcome dropped = router.route(blocked, recipient);
            assertEquals(PolicyTarget.DROP, dropped.decision().target(),
                    dropped.decision().reason());
            assertEquals("blocked", dropped.decision().reason());
            assertEquals(blocked.id(), dropped.message().id());

            Message allowed = message(emitter, "allow this");
            RouteOutcome delivered = router.route(allowed, recipient);
            assertEquals(PolicyTarget.LOG, delivered.decision().target(),
                    delivered.decision().reason());
            assertEquals("policy", delivered.decision().reason());
            assertEquals(allowed.id(), delivered.message().id());

            // Third unit: the kernel was booted once and reused; the guest
            // still reads the new content instead of a cached decision.
            RouteOutcome droppedAgain = router.route(
                    message(emitter, "block again"), recipient);
            assertEquals(PolicyTarget.DROP, droppedAgain.decision().target());
            assertEquals("blocked", droppedAgain.decision().reason());
            assertEquals(1, router.boots(), "the kernel must boot only once");
        } finally {
            router.close();
        }
    }

    /**
     * The EARLY policy is registered after both NORMAL policies. The payload
     * chain only survives if runlevel is evaluated before {@code reg_order}
     * and the NORMAL policies run in registration order. The same chain checks
     * that {@code cancelled} and the payload written by EARLY reach LATE.
     */
    @Test
    void ordersByRunlevelThenRegistrationOrderAndInheritsState() throws IOException {
        Path configDir = policyDir(temp.resolve("iflow-32-order"));
        Iflow32Router router = newRouter(configDir);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow order"),
                    Actor.unknown("recipient"));
            assertEquals(PolicyTarget.LOG, outcome.decision().target(),
                    outcome.decision().reason());
            assertEquals("policy", outcome.decision().reason());
        } finally {
            router.close();
        }
    }

    /**
     * The NORMAL policy is subscribed to {@code EVENT_ANY} and attempts an
     * exact registration of the same event type after it. The bus must return
     * {@code CONFLICT}; any other status removes the subscriptions, so LATE
     * cannot see the inherited payload and the chain fails closed.
     */
    @Test
    void acceptsEventAnyAndRejectsOverlappingRegistration() throws IOException {
        Path configDir = policyDir(temp.resolve("iflow-32-any"));
        Iflow32Router router = newRouter(configDir);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow any"),
                    Actor.unknown("recipient"));
            assertEquals(PolicyTarget.LOG, outcome.decision().target(),
                    outcome.decision().reason());
            assertEquals("policy", outcome.decision().reason());
        } finally {
            router.close();
        }
    }

    /**
     * LATE emits DELIVER and then CANCEL_EVENT for the same unit. The host
     * rejects the second with {@code DECISION_CONFLICT} and invalidates the
     * unit: neither decision is delivered and the router fails closed.
     */
    @Test
    void secondDecisionInvalidatesUnitWithoutDelivery() throws IOException {
        Path configDir = policyDir(temp.resolve("iflow-32-conflict"));
        Iflow32Router router = newRouter(configDir);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "double decision"),
                    Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
            assertEquals("iflow-32 policy produced no decision",
                    outcome.decision().reason());
        } finally {
            router.close();
        }
    }

    @Test
    void dispatchesThroughBusWorkersWhenSecondaryCoresExist() throws IOException {
        Path configDir = policyDir(temp.resolve("iflow-32-cores"));
        writeConfig(configDir, "config-version: 1.0\ncore-count: 3\n");
        Iflow32Router router = newRouter(configDir);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            Actor emitter = Actor.unknown("emitter");
            Actor recipient = Actor.unknown("recipient");

            RouteOutcome delivered = router.route(message(emitter, "allow worker"), recipient);
            assertEquals(PolicyTarget.LOG, delivered.decision().target(),
                    delivered.decision().reason());
            assertTrue(delivered.decision().reason().matches("core\\d{2}"),
                    delivered.decision().reason());
            assertFalse("core00".equals(delivered.decision().reason()),
                    "secondary core must run the worker");

            RouteOutcome dropped = router.route(message(emitter, "block worker"), recipient);
            assertEquals(PolicyTarget.DROP, dropped.decision().target(),
                    dropped.decision().reason());
            assertTrue(dropped.decision().reason().matches("core\\d{2}"),
                    dropped.decision().reason());
            assertEquals(1, router.boots(), "the kernel must boot only once");
        } finally {
            router.close();
        }
    }

    @Test
    void runsDistinctEventsInParallelAcrossSecondaryCores() throws Exception {
        Path configDir = policyDir(temp.resolve("iflow-32-parallel"));
        writeConfig(configDir, "config-version: 1.0\ncore-count: 3\n");

        CountDownLatch permissionGate = new CountDownLatch(3);
        PermissionChecker gated = (actor, permission) -> {
            permissionGate.countDown();
            try {
                return permissionGate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                return false;
            }
        };
        ChannelRegistry channels = ChannelRegistry.builder()
                .register(Channel.builder("chat")
                        .sendPermission("chat.send")
                        .receivePermission("chat.receive")
                        .build())
                .build();
        Iflow32Router router = new Iflow32Router(
                configDir, storageFor(configDir).module("iflow-32"),
                channels, gated, NoopLogger.INSTANCE);
        ExecutorService callers = Executors.newFixedThreadPool(3);
        try {
            assertTrue(router.isAvailable(), router::lastError);

            Actor emitter = Actor.unknown("emitter");
            Actor recipient = Actor.unknown("recipient");
            CountDownLatch start = new CountDownLatch(1);
            List<Message> messages = new ArrayList<>();
            List<Future<RouteOutcome>> futures = new ArrayList<>();
            for (int index = 0; index < 3; index++) {
                Message candidate = message(emitter,
                        index == 2 ? "block parallel" : "allow parallel " + index);
                messages.add(candidate);
                futures.add(callers.submit(() -> {
                    start.await();
                    return router.route(candidate, recipient);
                }));
            }
            start.countDown();

            Set<String> cores = new HashSet<>();
            int dropped = 0;
            int delivered = 0;
            for (int index = 0; index < futures.size(); index++) {
                RouteOutcome outcome = futures.get(index).get(30, TimeUnit.SECONDS);
                String reason = outcome.decision().reason();
                assertTrue(reason.matches("core\\d{2}"), reason);
                cores.add(reason);
                // Each future is tied to its own message and its own frame.
                // A cross-event frame leak changes this target or the guest
                // mident/event_seq check, so the chain fails closed.
                PolicyTarget expected = index == 2 ? PolicyTarget.DROP : PolicyTarget.LOG;
                assertEquals(expected, outcome.decision().target(),
                        "event " + index + ": " + reason);
                assertEquals(messages.get(index).id(), outcome.message().id(),
                        "event " + index + " must keep its own message");
                if (expected == PolicyTarget.DROP) {
                    dropped++;
                } else {
                    delivered++;
                }
            }
            assertEquals(1, dropped, "one event must be cancelled");
            assertEquals(2, delivered, "two events must be delivered");
            assertTrue(cores.size() >= 2,
                    "distinct events must use distinct cores: " + cores);
            assertEquals(1, router.boots(), "the kernel must boot only once");
        } finally {
            callers.shutdownNow();
            router.close();
        }
    }

    @Test
    void rejectsSingleProgramRomWithoutBusAndPolicy() throws IOException {
        Path configDir = Files.createDirectories(temp.resolve("single"));
        copyPolicy(configDir, "/rom/v3/policy-route.rom");
        Iflow32Router router = newRouter(configDir);
        try {
            assertFalse(router.isAvailable());
            assertTrue(router.lastError().contains("at least two PROGRAM"),
                    router.lastError());
            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow"), Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
            assertTrue(outcome.decision().reason().contains("at least two PROGRAM"),
                    outcome.decision().reason());
        } finally {
            router.close();
        }
    }

    @Test
    void rejectsPolicyBeforeBusInTocOrder() throws IOException {
        Path configDir = Files.createDirectories(temp.resolve("swapped"));
        byte[] rom = readResource("/rom/v3/policy-bus.rom");
        Files.write(configDir.resolve(Iflow32Router.POLICY_FILE), swapPrograms(rom));
        Iflow32Router router = newRouter(configDir);
        try {
            assertFalse(router.isAvailable());
            assertTrue(router.lastError().contains("first PROGRAM"),
                    router.lastError());
            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow"), Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
        } finally {
            router.close();
        }
    }

    @Test
    void rejectsPolicyWithoutCapabilities() throws IOException {
        Path configDir = Files.createDirectories(temp.resolve("caps"));
        byte[] rom = readResource("/rom/v3/policy-bus.rom");
        Files.write(configDir.resolve(Iflow32Router.POLICY_FILE), withoutCapabilities(rom, 2));
        Iflow32Router router = newRouter(configDir);
        try {
            assertFalse(router.isAvailable());
            assertTrue(router.lastError().contains("at least one capability"),
                    router.lastError());
            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow"), Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
        } finally {
            router.close();
        }
    }

    @Test
    void reportsUnavailableWhenPolicyIsMissing() throws IOException {
        Path configDir = Files.createDirectories(temp.resolve("empty"));
        Iflow32Router router = newRouter(configDir);
        try {
            assertFalse(router.isAvailable());
            assertTrue(router.lastError().contains(Iflow32Router.POLICY_FILE));
            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow"), Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
            assertTrue(outcome.decision().reason().contains("unavailable"),
                    outcome.decision().reason());
        } finally {
            router.close();
        }
    }

    @Test
    void reportsUnavailableWhenPolicyIsNotAV3Rom() throws IOException {
        Path configDir = Files.createDirectories(temp.resolve("broken"));
        Files.writeString(configDir.resolve(Iflow32Router.POLICY_FILE), "not a rom");
        Iflow32Router router = newRouter(configDir);
        try {
            assertFalse(router.isAvailable());
            assertFalse(router.lastError().isBlank());
            RouteOutcome outcome = router.route(
                    message(Actor.unknown("emitter"), "allow"), Actor.unknown("recipient"));
            assertEquals(PolicyTarget.REJECT, outcome.decision().target());
        } finally {
            router.close();
        }
    }

    private Iflow32Router newRouter(Path configDir) {
        return new Iflow32Router(configDir, storageFor(configDir).module("iflow-32"),
                ChannelRegistry.empty(), PermissionChecker.ALLOW_ALL, NoopLogger.INSTANCE);
    }

    private static StorageService storageFor(Path dataDir) {
        return StorageBootstrap.open(dataDir, NoopLogger.INSTANCE);
    }

    private static void writeConfig(Path dataDir, String yaml) throws IOException {
        Path file = dataDir.resolve("config/iflow-32/config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
    }

    private static Path policyDir(Path dir) throws IOException {
        Files.createDirectories(dir);
        copyPolicy(dir, "/rom/v3/policy-bus.rom");
        return dir;
    }

    private static void copyPolicy(Path dir, String resource) throws IOException {
        Files.write(dir.resolve(Iflow32Router.POLICY_FILE), readResource(resource));
    }

    private static byte[] readResource(String resource) throws IOException {
        try (InputStream rom = Iflow32RouterTest.class.getResourceAsStream(resource)) {
            if (rom == null) {
                throw new IOException("missing test resource " + resource);
            }
            return rom.readAllBytes();
        }
    }

    private static byte[] swapPrograms(byte[] rom) {
        int first = findProgram(rom, 0);
        int second = findProgram(rom, 1);
        byte[] copy = Arrays.copyOfRange(rom, first, first + 64);
        System.arraycopy(rom, second, rom, first, 64);
        System.arraycopy(copy, 0, rom, second, 64);
        reseal(rom);
        return rom;
    }

    private static byte[] withoutCapabilities(byte[] rom, int programIndex) {
        int toc = findProgram(rom, programIndex);
        int segment = u32(rom, toc + 4);
        int size = u32(rom, toc + 8);
        putU32(rom, segment + 20, 0);
        putU32(rom, segment + 24, 0);
        byte[] segmentHash = sha256(Arrays.copyOfRange(rom, segment, segment + size));
        System.arraycopy(segmentHash, 0, rom, toc + 24, 32);
        reseal(rom);
        return rom;
    }

    private static int findProgram(byte[] rom, int wanted) {
        int toc = u32(rom, 28);
        int count = u16(rom, 32);
        int seen = 0;
        for (int i = 0; i < count; i++) {
            int base = toc + i * 64;
            if ((rom[base] & 0xFF) == 4) {
                if (seen == wanted) {
                    return base;
                }
                seen++;
            }
        }
        throw new IllegalArgumentException("missing PROGRAM " + wanted);
    }

    private static void reseal(byte[] rom) {
        int size = u32(rom, 20);
        Arrays.fill(rom, 48, 80, (byte) 0);
        byte[] hash = sha256(Arrays.copyOf(rom, size));
        System.arraycopy(hash, 0, rom, 48, 32);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    private static int u16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static int u32(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    private static void putU32(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    private static Message message(Actor emitter, String text) {
        return Message.builder()
                .sender(emitter)
                .channel("chat")
                .text(text)
                .build();
    }

    private enum NoopLogger implements PluginLogger {
        INSTANCE;

        @Override
        public void info(String message, Object... args) {
        }

        @Override
        public void warn(String message, Object... args) {
        }

        @Override
        public void error(String message, Object... args) {
        }

        @Override
        public void error(String message, Throwable throwable) {
        }

        @Override
        public void debug(String message, Object... args) {
        }
    }
}
