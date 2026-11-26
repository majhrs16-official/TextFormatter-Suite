package me.majhrs16.suite.iflow.vm.host.v3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Message;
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
        assertEquals(0, bridge.decision(7).orElseThrow().target());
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
}
