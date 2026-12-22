package me.majhrs16.suite.chattranslator;

import me.majhrs16.suite.api.config.ConfigVersionException;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.spi.TranslatorManager;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageException;
import me.majhrs16.suite.storage.StorageService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendConfigTest {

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
    void openStorage() {
        storage = StorageBootstrap.open(dir, LOGGER);
    }

    @AfterEach
    void closeStorage() {
        if (storage != null) {
            storage.close();
        }
    }

    private ConfigStorage moduleStorage() {
        return storage.module("chattranslator");
    }

    private Path canonicalTranslators() throws Exception {
        Path translators = dir.resolve("config/chattranslator/translators");
        Files.createDirectories(translators);
        return translators;
    }

    private void switchToJsonBackend() throws Exception {
        storage.close();
        Path bootstrap = dir.resolve(StorageBootstrap.RELATIVE_PATH);
        Files.createDirectories(bootstrap.getParent());
        Files.writeString(bootstrap, "backend: json\nconfig-version: 1.0\n");
        storage = StorageBootstrap.open(dir, LOGGER);
    }

    @Test
    void emptyDirectoryYieldsFallbackOnlyManager() {
        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals("none", manager.active().name());
        assertFalse(manager.active().isAvailable());
    }

    @Test
    void loadsActiveGoogleAndSkipsInactiveLibre() throws Exception {
        Path translators = canonicalTranslators();
        Files.writeString(translators.resolve("google.yml"), """
            provider: google
            active: true
            pool:
              max-concurrent: 6
            config-version: 1.0
            """);
        Files.writeString(translators.resolve("libre.yml"), """
            provider: libre
            active: false
            base-url: https://libretranslate.example
            config-version: 1.0
            """);

        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals(1, manager.providers().size());
        assertEquals("google", manager.active().name());
    }

    @Test
    void libreRequiresBaseUrlWhenActive() throws Exception {
        Path translators = canonicalTranslators();
        Files.writeString(translators.resolve("libre.yml"), """
            provider: libre
            active: true
            config-version: 1.0
            """);

        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertTrue(manager.providers().isEmpty(), "libre sin base-url no debe registrarse");
    }

    @Test
    void malformedYamlSkipsFileWithoutKillingTheRest() throws Exception {
        Path translators = canonicalTranslators();
        Files.writeString(translators.resolve("broken.yml"), "provider: [google");
        Files.writeString(translators.resolve("google.yml"), """
            provider: google
            active: true
            config-version: 1.0
            """);

        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals(1, manager.providers().size());
        assertEquals("google", manager.active().name());
    }

    @Test
    void googleRegistersBeforeLibreRegardlessOfDirectoryOrder() throws Exception {
        Path translators = canonicalTranslators();
        Files.writeString(translators.resolve("libre.yml"), """
            provider: libre
            active: true
            base-url: https://libretranslate.example
            config-version: 1.0
            """);
        Files.writeString(translators.resolve("google.yml"), """
            provider: google
            active: true
            config-version: 1.0
            """);

        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals(2, manager.providers().size());
        assertEquals("google", manager.providers().get(0).name());
        assertEquals("libre", manager.providers().get(1).name());
    }

    @Test
    void legacyTranslatorsLocationIsIgnored() throws Exception {
        Path legacy = dir.resolve("translators");
        Files.createDirectories(legacy);
        Files.writeString(legacy.resolve("google.yml"), """
            provider: google
            active: true
            config-version: 1.0
            """);

        assertEquals("none", BackendConfig.load(moduleStorage()).active().name());
    }

    @Test
    void canonicalTranslatorsWinOverLegacy() throws Exception {
        Path canonical = canonicalTranslators();
        Files.writeString(canonical.resolve("google.yml"),
            "provider: google\nactive: true\nconfig-version: 1.0\n");
        Path legacy = dir.resolve("translators");
        Files.createDirectories(legacy);
        Files.writeString(legacy.resolve("libre.yml"),
            "provider: libre\nactive: true\nbase-url: https://x\nconfig-version: 1.0\n");

        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals(1, manager.providers().size());
        assertEquals("google", manager.active().name());
    }

    @Test
    void loadsChatTranslatorConfigFromCanonicalLocation() throws Exception {
        Path configDir = dir.resolve("config/chattranslator");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("config.yml"), """
            default-backend: libre
            context-override-enabled: false
            cache-max-size: 42
            config-version: 1.0
            """);

        ChatTranslatorConfig.Config config = ChatTranslatorConfig.load(moduleStorage());

        assertEquals("libre", config.defaultBackend());
        assertFalse(config.contextOverrideEnabled());
        assertEquals(42, config.cacheMaxSize());
    }

    @Test
    void legacyChatTranslatorConfigIsIgnored() throws Exception {
        Files.createDirectories(dir.resolve("chattranslator"));
        Files.writeString(dir.resolve("chattranslator/config.yml"),
            "default-backend: libre\nconfig-version: 1.0\n");

        ChatTranslatorConfig.Config config = ChatTranslatorConfig.load(moduleStorage());

        assertEquals("google", config.defaultBackend());
    }

    @Test
    void missingConfigVersionInTranslatorFileFailsExplicitly() throws Exception {
        Path translators = canonicalTranslators();
        Files.writeString(translators.resolve("google.yml"), "provider: google\nactive: true\n");

        assertThrows(ConfigVersionException.class,
            () -> BackendConfig.load(moduleStorage()));
    }

    @Test
    void missingConfigVersionInChatTranslatorConfigFailsExplicitly() throws Exception {
        Path configDir = dir.resolve("config/chattranslator");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("config.yml"), "default-backend: libre\n");

        assertThrows(ConfigVersionException.class,
            () -> ChatTranslatorConfig.load(moduleStorage()));
    }

    @Test
    void malformedChatTranslatorConfigFailsExplicitly() throws Exception {
        Path configDir = dir.resolve("config/chattranslator");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("config.yml"),
            "default-backend: [libre\nconfig-version: 1.0\n");

        assertThrows(StorageException.class,
            () -> ChatTranslatorConfig.load(moduleStorage()));
    }

    @Test
    void missingChatTranslatorConfigUsesDefaults() {
        ChatTranslatorConfig.Config config = ChatTranslatorConfig.load(moduleStorage());

        assertEquals("google", config.defaultBackend());
        assertTrue(config.contextOverrideEnabled());
    }

    @Test
    void loadsConfigAndTranslatorsFromJsonBackend() throws Exception {
        switchToJsonBackend();
        Path configDir = dir.resolve("config/chattranslator");
        Path translators = configDir.resolve("translators");
        Files.createDirectories(translators);
        Files.writeString(configDir.resolve("config.json"), """
            {
              "default-backend": "google",
              "cache-max-size": 77,
              "config-version": "1.0"
            }
            """);
        Files.writeString(translators.resolve("google.json"), """
            {
              "provider": "google",
              "active": true,
              "config-version": "1.0"
            }
            """);

        ChatTranslatorConfig.Config config = ChatTranslatorConfig.load(moduleStorage());
        TranslatorManager manager = BackendConfig.load(moduleStorage());

        assertEquals(77, config.cacheMaxSize());
        assertEquals(1, manager.providers().size());
        assertEquals("google", manager.active().name());
    }

    @Test
    void rejectsYamlFileUnderJsonBackend() throws Exception {
        switchToJsonBackend();
        Path translators = dir.resolve("config/chattranslator/translators");
        Files.createDirectories(translators);
        Files.writeString(translators.resolve("google.yml"), """
            provider: google
            active: true
            config-version: 1.0
            """);

        assertThrows(StorageException.class,
            () -> BackendConfig.load(moduleStorage()));
    }
}
