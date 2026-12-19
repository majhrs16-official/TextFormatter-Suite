package me.majhrs16.suite.syncfabric;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SyncFabricActivatorTest {

    @Test
    void declaresInWorldCapabilities() {
        SyncFabricActivator activator = new SyncFabricActivator();

        assertTrue(activator.descriptor().provides().stream()
                .anyMatch(capability -> capability.name().equals("inworld-signs")));
        assertTrue(activator.descriptor().provides().stream()
                .anyMatch(capability -> capability.name().equals("inworld-containers")));
        assertTrue(activator.descriptor().provides().stream()
                .anyMatch(capability -> capability.name().equals("inworld-books")));
    }
}
