package me.majhrs16.suite.iflow.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import me.majhrs16.suite.api.config.ConfigVersionException;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IflowConfigTest {

    @TempDir
    Path dir;

    private StorageService storage;

    @AfterEach
    void closeStorage() {
        if (storage != null) {
            storage.close();
        }
    }

    private ConfigStorage module() {
        if (storage == null) {
            storage = StorageBootstrap.open(dir, logger());
        }
        return storage.module("iflow");
    }

    private void writeConfig(String yaml) throws Exception {
        Path file = dir.resolve("config/iflow/config.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
    }

    private void useJsonBackend() throws Exception {
        Path bootstrap = dir.resolve("config/storage/config.yml");
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
    }

    @Test
    void missingFileUsesFirewallAndFallback() {
        IflowConfig config = IflowConfig.load(module(), logger());

        assertEquals("iflow-firewall", config.engine());
        assertTrue(config.fallback());
    }

    @Test
    void loadsCanonicalEngine() throws Exception {
        writeConfig("""
                engine: iflow-wasm
                fallback-on-unavailable: false
                config-version: 1.0
                """);

        IflowConfig config = IflowConfig.load(module(), logger());

        assertEquals("iflow-wasm", config.engine());
        assertFalse(config.fallback());
    }

    @Test
    void ignoresDefaultBackendAlias() throws Exception {
        writeConfig("default-backend: vm\nconfig-version: 1.0\n");

        assertEquals("iflow-firewall", IflowConfig.load(module(), logger()).engine());
    }

    @Test
    void ignoresFallbackAlias() throws Exception {
        writeConfig("""
                engine: iflow-16
                fallback: false
                config-version: 1.0
                """);

        assertTrue(IflowConfig.load(module(), logger()).fallback());
    }

    @Test
    void missingConfigVersionFailsExplicitly() throws Exception {
        writeConfig("engine: wasm\n");

        assertThrows(ConfigVersionException.class, () -> IflowConfig.load(module(), logger()));
    }

    @Test
    void invalidYamlFallsBackToDefaults() throws Exception {
        writeConfig("engine: [unterminated\n");

        IflowConfig config = IflowConfig.load(module(), logger());

        assertEquals("iflow-firewall", config.engine());
        assertTrue(config.fallback());
    }

    @Test
    void loadsJsonBackendIndependently() throws Exception {
        useJsonBackend();
        Path file = dir.resolve("config/iflow/config.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {"engine":"iflow-wasm","fallback-on-unavailable":false,"config-version":"1.0"}
                """);

        IflowConfig config = IflowConfig.load(module(), logger());

        assertEquals("iflow-wasm", config.engine());
        assertFalse(config.fallback());
    }

    @Test
    void normalizeKeepsUnknownNamesForExplicitFailure() {
        assertEquals("custom-backend", IflowConfig.normalize("custom-backend"));
        assertEquals("wasm", IflowConfig.normalize("wasm"));
        assertEquals("iflow-firewall", IflowConfig.normalize(null));
        assertEquals("iflow-firewall", IflowConfig.normalize(" "));
    }

    private static PluginLogger logger() {
        List<String> messages = new ArrayList<>();
        return new PluginLogger() {
            @Override public void info(String message, Object... args) { messages.add(message); }
            @Override public void warn(String message, Object... args) { messages.add(message); }
            @Override public void error(String message, Object... args) { messages.add(message); }
            @Override public void error(String message, Throwable throwable) { messages.add(message); }
            @Override public void debug(String message, Object... args) { messages.add(message); }
        };
    }
}
