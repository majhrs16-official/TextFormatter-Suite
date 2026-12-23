package me.majhrs16.suite.iflow.vm.host.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import me.majhrs16.suite.api.channel.Channel;
import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.TlvCodec;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.ColorMode;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.sync.HostActionContext;
import me.majhrs16.suite.api.sync.SyncCall;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.iflow.vm.isa.v3.HostStatus;

class V3HostBridgeTest {

    @Test
    void reservesPidentZeroForTheBus() {
        V3HostBridge bridge = bridge(Map.of(1,
                new ProgramIdentity("sha256-policy", Set.of("message_id"))));

        assertFalse(bridge.verifyProgram(0));
        assertTrue(bridge.capabilities(0).isEmpty());
        assertTrue(bridge.verifyProgram(1));
        assertEquals(Set.of("message_id"), bridge.capabilities(1));
        assertFalse(bridge.verifyProgram(2));
        assertTrue(bridge.capabilities(2).isEmpty());
    }

    @Test
    void rejectsAnExplicitIdentityForTheBus() {
        assertThrows(IllegalArgumentException.class, () -> bridge(Map.of(0,
                new ProgramIdentity("sha256-bus", Set.of()))));
    }

    @Test
    void acceptsWidePidentsAndRejectsNoIdentity() {
        V3HostBridge wide = bridge(Map.of(64,
                new ProgramIdentity("sha256-policy", Set.of()),
                0xFFFF_FFFE, new ProgramIdentity("sha256-last", Set.of())));
        assertTrue(wide.verifyProgram(64));
        assertTrue(wide.verifyProgram(0xFFFF_FFFE));

        assertThrows(IllegalArgumentException.class, () -> bridge(Map.of(0xFFFF_FFFF,
                new ProgramIdentity("sha256-invalid", Set.of()))));
    }

    @Test
    void rejectsSecondDecisionForTheSameUnit() throws HostServiceException {
        V3HostBridge bridge = bridge(Map.of(1,
                new ProgramIdentity("sha256-policy", Set.of("message_id"))));
        bridge.open(7, message("allow"), Actor.unknown("emitter"), Actor.unknown("recipient"));

        bridge.routeDecision(1, 7, 0, "first", null);

        HostServiceException conflict = assertThrows(HostServiceException.class,
                () -> bridge.routeDecision(1, 7, 1, "second", null));
        assertEquals(HostStatus.CONFLICT, conflict.status());
        assertTrue(conflict.getMessage().contains("DECISION_CONFLICT"));
        assertTrue(bridge.decision(7).isEmpty());
    }

    @Test
    void appliesChannelMutationAndRejectsSecondChange() throws HostServiceException {
        V3HostBridge bridge = new V3HostBridge(
                ChannelRegistry.empty(), PermissionChecker.ALLOW_ALL, V3HostBridgeTest::fakeBus,
                Map.of(1, new ProgramIdentity("a".repeat(64), Set.of())));
        bridge.open(7, message("hello"), Actor.unknown("emitter"), Actor.unknown("recipient"));

        SyncResult first = bridge.syncInvoke(1, 7, "textformatter", "channel.set",
                TlvCodec.mapValue(Map.of("channel", TlvCodec.stringValue("private"))),
                null, null);

        assertEquals(new SyncResult.Ok(null), first);
        assertEquals("private", bridge.message(7).orElseThrow().channel());

        SyncResult second = bridge.syncInvoke(1, 7, "textformatter", "channel.set",
                TlvCodec.mapValue(Map.of("channel", TlvCodec.stringValue("chat"))),
                null, null);

        assertTrue(second instanceof SyncResult.Conflict, second.toString());
        assertEquals("chat", bridge.message(7).orElseThrow().channel());
        HostServiceException rejected = assertThrows(HostServiceException.class,
                () -> bridge.routeDecision(1, 7, 0, "deliver", null));
        assertEquals(HostStatus.CONFLICT, rejected.status());
    }

    @Test
    void permissionCheckRequiresAKnownChannel() throws HostServiceException {
        AtomicInteger checks = new AtomicInteger();
        ChannelRegistry channels = ChannelRegistry.builder()
                .register(Channel.builder("chat").build())
                .build();
        V3HostBridge bridge = new V3HostBridge(channels,
                (actor, permission) -> {
                    checks.incrementAndGet();
                    return "allowed".equals(permission);
                }, () -> null,
                Map.of(1, new ProgramIdentity("a".repeat(64), Set.of())));
        bridge.open(7, message("hello"), Actor.unknown("emitter"), Actor.unknown("recipient"));

        assertTrue(bridge.permissionCheck(1, 7, "actor", "chat", "allowed"));
        assertEquals(1, checks.get());
        assertFalse(bridge.permissionCheck(1, 7, "actor", "unknown", "allowed"));
        assertFalse(bridge.permissionCheck(1, 7, "actor", "", "allowed"));
        assertEquals(1, checks.get());
    }

    @Test
    void readsTypedPropertiesAndKeepsNullDistinctFromAbsent() throws HostServiceException {
        V3HostBridge bridge = new V3HostBridge(
                ChannelRegistry.builder()
                        .register(Channel.builder("chat").rateLimitPerSecond(5).build())
                        .build(),
                PermissionChecker.ALLOW_ALL, () -> null,
                Map.of(1, new ProgramIdentity("a".repeat(64), Set.of())));
        Actor emitter = new Actor(null, "emitter", Actor.ActorKind.PLAYER, Language.EN, null);
        Actor recipient = new Actor(null, "recipient", Actor.ActorKind.PLAYER, Language.ES, null);
        bridge.open(7, Message.builder()
                .sender(emitter)
                .direction(Direction.others())
                .text("hola")
                .channel("chat")
                .langSource(Language.ES)
                .langTarget(Language.FR)
                .colorMode(ColorMode.FORCE)
                .formatPapi(true)
                .translate(false)
                .build(), emitter, recipient);

        assertEquals(TlvCodec.stringValue("hola"),
                bridge.propertyRead(1, 7, "message", "content", Map.of()).orElseThrow());
        assertEquals(TlvCodec.stringValue("OTHERS"),
                bridge.propertyRead(1, 7, "message", "direction", Map.of()).orElseThrow());
        assertEquals(TlvCodec.boolValue(true),
                bridge.propertyRead(1, 7, "message", "formatPapi", Map.of()).orElseThrow());
        assertEquals(TlvCodec.boolValue(false),
                bridge.propertyRead(1, 7, "message", "translate", Map.of()).orElseThrow());
        assertEquals(TlvCodec.i64Value(5),
                bridge.propertyRead(1, 7, "channel", "rate", Map.of()).orElseThrow());
        assertTrue(bridge.propertyRead(1, 7, "message", "unknown", Map.of()).isEmpty());

        bridge.open(8, Message.builder().sender(emitter).text("no channel").build(),
                emitter, recipient);
        assertEquals(TlvCodec.nullValue(),
                bridge.propertyRead(1, 8, "message", "channel", Map.of()).orElseThrow());
        assertTrue(bridge.propertyExists(1, 8, "message", "channel"));
        assertTrue(bridge.propertyRead(1, 8, "channel", "name", Map.of()).isEmpty());
        assertFalse(bridge.propertyExists(1, 8, "message", "unknown"));
    }

    private static Message message(String text) {
        return Message.builder()
                .sender(Actor.unknown("emitter"))
                .channel("chat")
                .text(text)
                .build();
    }

    private static V3HostBridge bridge(Map<Integer, ProgramIdentity> programs) {
        return new V3HostBridge(ChannelRegistry.empty(), PermissionChecker.ALLOW_ALL,
                () -> null, programs);
    }

    private static SyncBus fakeBus() {
        return (SyncBus) java.lang.reflect.Proxy.newProxyInstance(
                SyncBus.class.getClassLoader(), new Class<?>[]{SyncBus.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "sinkNames" -> Set.of();
                    case "invokeHost" -> {
                        SyncCall call = (SyncCall) args[0];
                        HostActionContext context = (HostActionContext) args[1];
                        yield new SyncResult.Ok(context.message().withChannel(
                                (String) call.args().get("channel")));
                    }
                    case "toString" -> "FakeSyncBus";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
