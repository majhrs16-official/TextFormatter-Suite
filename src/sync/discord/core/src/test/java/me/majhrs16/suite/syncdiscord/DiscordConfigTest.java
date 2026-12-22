package me.majhrs16.suite.syncdiscord;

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

class DiscordConfigTest {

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
        return storage.module("sync-discord");
    }

    private Path canonical() throws Exception {
        Path file = dir.resolve("config/sync-discord/config.yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileIsNotUsable() {
        DiscordConfig config = DiscordConfig.load(module());

        assertFalse(config.enabled());
        assertFalse(config.usable());
        assertFalse(config.hasChannel());
    }

    @Test
    void readsCanonicalFile() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            token: discord-token
            channel: 12345
            config-version: 1.0
            """);

        DiscordConfig config = DiscordConfig.load(module());

        assertTrue(config.usable());
        assertTrue(config.hasChannel());
        assertEquals("discord-token", config.token());
        assertEquals(12345L, config.channelId());
        assertEquals(DiscordConfig.DEFAULT_FORMAT, config.format());
        assertEquals(DiscordConfig.DEFAULT_TRANSPORT, config.transport());
    }

    @Test
    void readsTheSelectedTransportAdapter() throws Exception {
        Files.writeString(canonical(), """
            enabled: true
            token: discord-token
            channel: 12345
            transport: jdk
            config-version: 1.0
            """);

        assertEquals("jdk", DiscordConfig.load(module()).transport());
    }

    @Test
    void enabledWithoutTokenIsNotUsable() throws Exception {
        Files.writeString(canonical(), "enabled: true\nchannel: 1\nconfig-version: 1.0\n");

        assertFalse(DiscordConfig.load(module()).usable());
    }

    @Test
    void missingChannelStillAllowsConnection() throws Exception {
        Files.writeString(canonical(), "enabled: true\ntoken: t\nconfig-version: 1.0\n");

        DiscordConfig config = DiscordConfig.load(module());

        assertTrue(config.usable());
        assertFalse(config.hasChannel());
        assertEquals(0L, config.channelId());
    }

    @Test
    void legacyFileIsIgnored() throws Exception {
        Path legacy = dir.resolve("sync/discord.yml");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy,
            "enabled: true\ntoken: viejo\nchannel: 9\nconfig-version: 1.0\n");

        DiscordConfig config = DiscordConfig.load(module());

        assertFalse(config.usable());
        assertEquals(0L, config.channelId());
    }
}
