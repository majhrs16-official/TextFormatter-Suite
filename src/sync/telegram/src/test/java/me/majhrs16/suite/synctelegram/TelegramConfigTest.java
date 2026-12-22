package me.majhrs16.suite.synctelegram;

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

class TelegramConfigTest {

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
        return storage.module("sync-telegram");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/sync-telegram/config.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileIsNotUsable() {
        TelegramConfig config = TelegramConfig.load(module());

        assertFalse(config.enabled());
        assertFalse(config.usable());
        assertEquals(0L, config.chatId());
    }

    @Test
    void readsCanonicalFile() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            token: bot-token
            chatId: -1001234567890
            config-version: 1.0
            """);

        TelegramConfig config = TelegramConfig.load(module());

        assertTrue(config.usable());
        assertEquals("bot-token", config.token());
        assertEquals(-1001234567890L, config.chatId());
    }

    @Test
    void enabledWithoutChatIdIsNotUsable() throws Exception {
        Files.writeString(canonical(), "enabled: true\ntoken: bot-token\nconfig-version: 1.0\n");

        assertFalse(TelegramConfig.load(module()).usable());
    }

    @Test
    void enabledWithoutTokenIsNotUsable() throws Exception {
        Files.writeString(canonical(), "enabled: true\nchatId: 42\nconfig-version: 1.0\n");

        assertFalse(TelegramConfig.load(module()).usable());
    }

    @Test
    void legacyFileIsIgnored() throws Exception {
        Path legacy = dir.resolve("sync/telegram.yml");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy,
            "enabled: true\ntoken: viejo\nchatId: 7\nconfig-version: 1.0\n");

        TelegramConfig config = TelegramConfig.load(module());

        assertFalse(config.usable());
        assertEquals(0L, config.chatId());
    }
}
