package me.majhrs16.suite.synccommon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import me.majhrs16.suite.api.config.ConfigVersionException;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageException;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SyncConfigTest {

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
        return storage.module("sync-common-test");
    }

    private Path canonical(String name) throws Exception {
        Path file = dir.resolve("config/sync-common-test/" + name + ".yml");
        Files.createDirectories(file.getParent());
        return file;
    }

    @Test
    void missingFileYieldsEmptyMap() {
        assertTrue(SyncConfig.read(module()).isEmpty());
        assertTrue(SyncConfig.read(module(), "other").isEmpty());
    }

    @Test
    void scalarRootFailsExplicitly() throws Exception {
        Files.writeString(canonical("scalar"), "solo-texto\n");

        assertThrows(StorageException.class, () -> SyncConfig.read(module(), "scalar"));
    }

    @Test
    void invalidFileFailsExplicitly() throws Exception {
        Files.writeString(canonical("broken"), "enabled: [sin-cerrar\n");

        assertThrows(StorageException.class, () -> SyncConfig.read(module(), "broken"));
    }

    @Test
    void readsScalarValues() throws Exception {
        Files.writeString(canonical("ok"), """
            enabled: true
            token: "  abc  "
            port: "9092"
            ratio: 2.5
            channel: 123456789012
            servers: [lobby, " survival "]
            delay: PT5S
            millis: 250
            config-version: 1.0
            """);

        Map<String, Object> map = SyncConfig.read(module(), "ok");

        assertTrue(SyncConfig.bool(map, "enabled", false));
        assertEquals("abc", SyncConfig.string(map, "token", ""));
        assertEquals(9092, SyncConfig.integer(map, "port", 0));
        assertEquals(2, SyncConfig.integer(map, "ratio", 0));
        assertEquals(123456789012L, SyncConfig.longValue(map, "channel", 0L));
        assertEquals(2.5, SyncConfig.doubleValue(map, "ratio", 0.0));
        assertEquals(List.of("lobby", "survival"), SyncConfig.stringList(map, "servers"));
        assertEquals(Duration.ofSeconds(5), SyncConfig.duration(map, "delay", Duration.ZERO));
        assertEquals(Duration.ofMillis(250), SyncConfig.duration(map, "millis", Duration.ZERO));
    }

    @Test
    void readsJsonThroughActiveBackend() throws Exception {
        storage.close();
        Path bootstrap = dir.resolve(StorageBootstrap.RELATIVE_PATH);
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        storage = StorageBootstrap.open(dir, LOGGER);
        Path json = dir.resolve("config/sync-common-test/config.json");
        Files.createDirectories(json.getParent());
        Files.writeString(json, """
            {
              "enabled": true,
              "port": 9093,
              "config-version": "1.0"
            }
            """);

        Map<String, Object> map = SyncConfig.read(module());

        assertTrue(SyncConfig.bool(map, "enabled", false));
        assertEquals(9093, SyncConfig.integer(map, "port", 0));
    }

    @Test
    void missingConfigVersionFailsExplicitly() throws Exception {
        Files.writeString(canonical("noversion"), "enabled: true\n");

        assertThrows(ConfigVersionException.class,
            () -> SyncConfig.read(module(), "noversion"));
    }

    @Test
    void fallsBackOnMissingOrInvalidValues() {
        Map<String, Object> map = Map.of("port", "no-es-numero", "enabled", "quizas");

        assertEquals(7, SyncConfig.integer(map, "port", 7));
        assertEquals(7L, SyncConfig.longValue(map, "port", 7L));
        assertFalse(SyncConfig.bool(map, "enabled", false));
        assertEquals("def", SyncConfig.string(map, "token", "def"));
        assertFalse(SyncConfig.bool(Map.of(), "enabled", false));
    }
}
