package me.majhrs16.suite.synchttp;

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

class HttpConfigTest {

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
        return storage.module("sync-http");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/sync-http/config.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileIsNotUsable() {
        HttpConfig config = HttpConfig.load(module());

        assertFalse(config.enabled());
        assertFalse(config.usable());
        assertEquals(HttpConfig.DEFAULT_PATH, config.inboundPath());
        assertEquals(HttpConfig.DEFAULT_BIND, config.bind());
    }

    @Test
    void readsCanonicalModuleFile() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            outboundUrl: "https://example.test/hook"
            inboundPort: 0
            inboundPath: "/events"
            bind: "127.0.0.1"
            authToken: "secret"
            hmacSecret: "hmac"
            config-version: 1.0
            """);

        HttpConfig config = HttpConfig.load(module());

        assertTrue(config.usable());
        assertEquals("https://example.test/hook", config.outboundUrl());
        assertEquals(0, config.inboundPort());
        assertEquals("/events", config.inboundPath());
        assertEquals("secret", config.authToken());
        assertEquals("hmac", config.hmacSecret());
    }

    @Test
    void enabledWithoutOutboundUrlIsNotUsable() throws Exception {
        Files.writeString(canonical(),
            "enabled: true\ninboundPort: 8080\nconfig-version: 1.0\n");

        assertFalse(HttpConfig.load(module()).usable());
    }

    @Test
    void invalidPortIsNotUsable() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            outboundUrl: "https://example.test/hook"
            inboundPort: 70000
            config-version: 1.0
            """);

        assertFalse(HttpConfig.load(module()).usable());
    }

    @Test
    void readsJsonThroughActiveBackend() throws Exception {
        storage.close();
        Path bootstrap = dir.resolve(StorageBootstrap.RELATIVE_PATH);
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        storage = StorageBootstrap.open(dir, LOGGER);
        Path file = dir.resolve("config/sync-http/config.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            {
              "enabled": true,
              "outboundUrl": "https://example.test/json",
              "inboundPort": 8081,
              "config-version": "1.0"
            }
            """);

        HttpConfig config = HttpConfig.load(module());

        assertTrue(config.usable());
        assertEquals("https://example.test/json", config.outboundUrl());
        assertEquals(8081, config.inboundPort());
    }
}
