package me.majhrs16.suite.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ObservabilityConfigTest {

    private static final PluginLogger LOGGER = new PluginLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    };

    @TempDir
    Path dir;

    private StorageService storage;

    @BeforeEach
    void open() {
        storage = StorageBootstrap.open(dir, LOGGER);
    }

    @AfterEach
    void close() {
        if (storage != null) {
            storage.close();
        }
    }

    private ConfigStorage module() {
        return storage.module("observability");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/observability/config.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileUsesEnabledDefaults() {
        ObservabilityConfig config = ObservabilityConfig.load(module());

        assertTrue(config.enabled());
        assertTrue(config.usable());
        assertEquals(ObservabilityConfig.DEFAULT_PORT, config.metricsPort());
        assertEquals(ObservabilityConfig.DEFAULT_BIND, config.metricsBind());
    }

    @Test
    void readsModuleConfigDirectory() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            metricsPort: 0
            metricsBind: 127.0.0.1
            config-version: 1.0
            """);

        ObservabilityConfig config = ObservabilityConfig.load(module());

        assertTrue(config.usable());
        assertEquals(0, config.metricsPort());
    }

    @Test
    void disabledConfigIsNotUsable() throws Exception {
        Files.writeString(canonical(),
            "enabled: false\nmetricsPort: 9090\nconfig-version: 1.0\n");

        assertFalse(ObservabilityConfig.load(module()).usable());
    }

    @Test
    void invalidPortIsNotUsable() throws Exception {
        Files.writeString(canonical(),
            "enabled: true\nmetricsPort: 70000\nconfig-version: 1.0\n");

        assertFalse(ObservabilityConfig.load(module()).usable());
    }
}
