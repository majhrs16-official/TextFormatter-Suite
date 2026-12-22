package me.majhrs16.suite.iflow.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Iflow32ConfigTest {

    @TempDir
    Path dataDir;

    private Iflow32Config load(String yaml, List<String> warnings) throws IOException {
        Path file = dataDir.resolve("config/iflow-32/config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
        try (StorageService storage = StorageBootstrap.open(dataDir, logger())) {
            return Iflow32Config.load(storage.module("iflow-32"),
                    warnings == null ? null : warnings::add);
        }
    }

    @Test
    void missingFileUsesDefaults() throws IOException {
        try (StorageService storage = StorageBootstrap.open(dataDir, logger())) {
            Iflow32Config config = Iflow32Config.load(storage.module("iflow-32"), null);
            assertEquals(1, config.coreCount().coreCount());
            assertTrue(config.watchdog().enabled());
        }
    }

    @Test
    void missingKeysUseDefaults() throws IOException {
        Iflow32Config config = load("config-version: 1.0\n", null);
        assertEquals(1, config.coreCount().coreCount());
        assertTrue(config.watchdog().enabled());
    }

    @Test
    void loadsExplicitSingleCoreAndDisablesWatchdogWithWarning() throws IOException {
        List<String> warnings = new ArrayList<>();
        Iflow32Config config = load("""
                config-version: 1.0
                core-count: 1
                watchdog:
                  enabled: false
                """, warnings);

        assertEquals(1, config.coreCount().coreCount());
        assertFalse(config.coreCount().multicore());
        assertFalse(config.watchdog().enabled());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("watchdog disabled"));
    }

    @Test
    void loadsFullMulticoreRange() throws IOException {
        Iflow32Config two = load("config-version: 1.0\ncore-count: 2\n", null);
        assertEquals(2, two.coreCount().coreCount());
        assertTrue(two.coreCount().multicore());

        Iflow32Config max = load("config-version: 1.0\ncore-count: 64\n", null);
        assertEquals(64, max.coreCount().coreCount());
    }

    @Test
    void rejectsInvalidCoreCounts() throws IOException {
        for (String value : List.of("0", "65", "4294967297", "many", "1.5")) {
            String yaml = "config-version: 1.0\ncore-count: " + value + "\n";
            assertThrows(IllegalArgumentException.class, () -> load(yaml, null), value);
        }
    }

    @Test
    void rejectsMissingOrWrongConfigVersion() throws IOException {
        assertThrows(IllegalArgumentException.class,
                () -> load("core-count: 1\n", null));
        assertThrows(IllegalArgumentException.class,
                () -> load("config-version: 2.0\ncore-count: 1\n", null));
    }

    @Test
    void rejectsInvalidWatchdogInsteadOfGuessing() throws IOException {
        assertThrows(IllegalArgumentException.class,
                () -> load("config-version: 1.0\nwatchdog: false\n", null));
        assertThrows(IllegalArgumentException.class,
                () -> load("config-version: 1.0\nwatchdog:\n  enabled: maybe\n", null));
    }

    @Test
    void loadsJsonBackendIndependently() throws IOException {
        Path bootstrap = dataDir.resolve("config/storage/config.yml");
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        Path file = dataDir.resolve("config/iflow-32/config.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"config-version":"1.0","core-count":3,"watchdog":{"enabled":false}}
                """);

        try (StorageService storage = StorageBootstrap.open(dataDir, logger())) {
            List<String> warnings = new ArrayList<>();
            Iflow32Config config = Iflow32Config.load(
                    storage.module("iflow-32"), warnings::add);
            assertEquals(3, config.coreCount().coreCount());
            assertFalse(config.watchdog().enabled());
            assertEquals(1, warnings.size());
        }
    }

    private static PluginLogger logger() {
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { }
            @Override public void warn(String message, Object... args) { }
            @Override public void error(String message, Object... args) { }
            @Override public void error(String message, Throwable throwable) { }
            @Override public void debug(String message, Object... args) { }
        };
    }
}
