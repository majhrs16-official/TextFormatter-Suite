package me.majhrs16.suite.syncfabric;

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

class SyncFabricConfigTest {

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
        return storage.module("sync-fabric");
    }

    @Test
    void missingFileUsesSafeDefaults() {
        SyncFabricConfig config = SyncFabricConfig.load(module());

        assertTrue(config.enabled());
        assertTrue(config.logChatToConsole());
    }

    @Test
    void readsValuesFromConfig() throws Exception {
        Path file = dir.resolve("config/sync-fabric/config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                enabled: false
                log-chat-to-console: false
                config-version: 1.0
                """);

        SyncFabricConfig config = SyncFabricConfig.load(module());

        assertFalse(config.enabled());
        assertFalse(config.logChatToConsole());
    }
}
