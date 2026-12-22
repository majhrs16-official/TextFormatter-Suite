package me.majhrs16.suite.syncbukkit;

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

class SyncBukkitConfigTest {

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
        return storage.module("sync-bukkit");
    }

    @Test
    void missingFileUsesSafeDefaults() {
        SyncBukkitConfig config = SyncBukkitConfig.load(module());

        assertTrue(config.enabled());
        assertEquals(SyncBukkitConfig.ClaimMode.CANCEL_EVENT, config.claimMode());
        assertTrue(config.logChatToConsole());
    }

    @Test
    void readsClaimModeAndConsoleFlag() throws Exception {
        Path file = dir.resolve("config/sync-bukkit/config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                enabled: false
                claim-mode: clear-recipients
                log-chat-to-console: false
                config-version: 1.0
                """);

        SyncBukkitConfig config = SyncBukkitConfig.load(module());

        assertFalse(config.enabled());
        assertEquals(SyncBukkitConfig.ClaimMode.CLEAR_RECIPIENTS, config.claimMode());
        assertFalse(config.logChatToConsole());
    }

    @Test
    void unknownClaimModeFallsBackToCancelEvent() {
        assertEquals(SyncBukkitConfig.ClaimMode.CANCEL_EVENT,
                SyncBukkitConfig.ClaimMode.parse("not-a-mode"));
    }
}
