package me.majhrs16.suite.presets;

import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultPresetServiceTest {

    @TempDir
    Path tempDir;

    private StorageService storage;

    @AfterEach
    void closeStorage() {
        if (storage != null) {
            storage.close();
        }
    }

    private StorageService storage() {
        if (storage == null) {
            storage = StorageBootstrap.open(tempDir, new me.majhrs16.suite.api.spi.PluginLogger() {
                @Override public void info(String message, Object... args) { }
                @Override public void warn(String message, Object... args) { }
                @Override public void error(String message, Object... args) { }
                @Override public void error(String message, Throwable throwable) { }
                @Override public void debug(String message, Object... args) { }
            });
        }
        return storage;
    }

    @Test
    void persistsBuiltInPresetAndReloadsAfterSuccess() {
        PresetManager manager = new PresetManager(storage().module("presets"));
        DefaultPresetService service = new DefaultPresetService(manager, storage());
        AtomicReference<String> reloaded = new AtomicReference<>();

        assertThat(service.apply("standard", tempDir, reloaded::set)).isTrue();

        assertThat(reloaded.get()).isEqualTo("standard");
        assertThat(tempDir.resolve("config/suite/config.yml")).exists();
        assertThat(tempDir.resolve("config/textformatter/channels/chat.global.yml"))
            .exists();
    }

    @Test
    void unknownPresetDoesNotReload() {
        PresetManager manager = new PresetManager(storage().module("presets"));
        DefaultPresetService service = new DefaultPresetService(manager, storage());
        AtomicReference<String> reloaded = new AtomicReference<>();

        assertThat(service.apply("does-not-exist", tempDir, reloaded::set)).isFalse();

        assertThat(reloaded.get()).isNull();
        assertThat(tempDir.resolve("config/suite/config.yml")).doesNotExist();
    }

    @Test
    void listsCatalogIdentifiers() {
        PresetManager manager = new PresetManager(storage().module("presets"));
        DefaultPresetService service = new DefaultPresetService(manager, storage());

        assertThat(service.list()).contains("standard", "rpg");
    }
}
