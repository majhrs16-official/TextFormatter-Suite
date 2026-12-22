package me.majhrs16.suite.syncwebsocket;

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

class WebSocketSyncConfigTest {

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
        return storage.module("sync-websocket");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/sync-websocket/config.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileUsesDisabledDefaults() {
        WebSocketSyncConfig config = WebSocketSyncConfig.load(module());

        assertFalse(config.enabled());
        assertFalse(config.usable());
        assertEquals(WebSocketSyncConfig.DEFAULT_PORT, config.port());
        assertEquals(WebSocketSyncConfig.DEFAULT_BIND, config.bind());
        assertEquals("", config.token());
    }

    @Test
    void readsCanonicalFile() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            token: secreto
            port: 9099
            bind: 0.0.0.0
            config-version: 1.0
            """);

        WebSocketSyncConfig config = WebSocketSyncConfig.load(module());

        assertTrue(config.usable());
        assertEquals("secreto", config.token());
        assertEquals(9099, config.port());
        assertEquals("0.0.0.0", config.bind());
    }

    @Test
    void enabledWithoutTokenIsNotUsable() throws Exception {
        Files.writeString(canonical(), "enabled: true\nconfig-version: 1.0\n");

        assertFalse(WebSocketSyncConfig.load(module()).usable());
    }

    @Test
    void invalidPortFallsBackToDefault() throws Exception {
        Files.writeString(canonical(),
            "enabled: true\ntoken: t\nport: 70000\nconfig-version: 1.0\n");

        assertEquals(WebSocketSyncConfig.DEFAULT_PORT, WebSocketSyncConfig.load(module()).port());
    }

    @Test
    void legacyFileIsIgnored() throws Exception {
        Path legacy = dir.resolve("sync/websocket.yml");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy,
            "enabled: true\ntoken: viejo\nport: 9080\nconfig-version: 1.0\n");

        WebSocketSyncConfig config = WebSocketSyncConfig.load(module());

        assertFalse(config.usable());
        assertEquals(WebSocketSyncConfig.DEFAULT_PORT, config.port());
    }
}
