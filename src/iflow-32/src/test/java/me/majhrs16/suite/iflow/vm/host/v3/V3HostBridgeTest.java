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
    void rejectsPidentOutsideThePolicyRange() {
        assertThrows(IllegalArgumentException.class, () -> bridge(Map.of(64,
                new ProgramIdentity("sha256-policy", Set.of()))));
    }

    private static V3HostBridge bridge(Map<Integer, ProgramIdentity> programs) {
        return new V3HostBridge(ChannelRegistry.empty(), PermissionChecker.ALLOW_ALL,
                () -> null, programs);
    }
}
