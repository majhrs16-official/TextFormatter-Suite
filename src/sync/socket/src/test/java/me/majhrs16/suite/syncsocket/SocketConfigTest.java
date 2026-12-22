package me.majhrs16.suite.syncsocket;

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

class SocketConfigTest {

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
        return storage.module("sync-socket");
    }

    private Path canonical(String name) throws Exception {
        Path file = dir.resolve("config/sync-socket/" + name + ".yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFilesYieldDisabledConfigs() {
        SocketConfig tcp = SocketConfig.loadTcp(module());
        SocketConfig udp = SocketConfig.loadUdp(module());

        assertFalse(tcp.enabled());
        assertFalse(udp.enabled());
        assertFalse(tcp.usable());
        assertFalse(udp.usable());
        assertEquals("", tcp.remoteHost());
        assertEquals(0, tcp.localPort());
    }

    @Test
    void readsTcpAndUdpSeparately() throws Exception {
        Files.writeString(canonical("tcp"), """
            enabled: true
            remoteHost: 10.0.0.1
            remotePort: 9090
            localPort: 9091
            config-version: 1.0
            """);
        Files.writeString(canonical("udp"), """
            enabled: true
            remoteHost: 10.0.0.2
            remotePort: 9092
            config-version: 1.0
            """);

        SocketConfig tcp = SocketConfig.loadTcp(module());
        SocketConfig udp = SocketConfig.loadUdp(module());

        assertTrue(tcp.usable());
        assertEquals("10.0.0.1", tcp.remoteHost());
        assertEquals(9090, tcp.remotePort());
        assertEquals(9091, tcp.localPort());
        assertTrue(udp.usable());
        assertEquals(9092, udp.remotePort());
        assertEquals(0, udp.localPort());
    }

    @Test
    void enabledWithoutRemoteIsNotUsable() throws Exception {
        Files.writeString(canonical("tcp"), "enabled: true\nconfig-version: 1.0\n");

        assertFalse(SocketConfig.loadTcp(module()).usable());
    }

    @Test
    void invalidPortsAreNormalised() throws Exception {
        Files.writeString(canonical("tcp"), """
            enabled: true
            remoteHost: host
            remotePort: 99999
            localPort: -1
            config-version: 1.0
            """);

        SocketConfig config = SocketConfig.loadTcp(module());

        assertFalse(config.usable());
        assertEquals(0, config.remotePort());
        assertEquals(0, config.localPort());
    }

    @Test
    void legacyFilesAreIgnored() throws Exception {
        Path legacy = dir.resolve("sync/tcp.yml");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy,
            "enabled: true\nremoteHost: legacy\nremotePort: 9090\nconfig-version: 1.0\n");

        SocketConfig config = SocketConfig.loadTcp(module());

        assertFalse(config.usable());
        assertEquals("", config.remoteHost());
    }
}
