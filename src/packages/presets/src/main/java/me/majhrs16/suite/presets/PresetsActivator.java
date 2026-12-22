package me.majhrs16.suite.presets;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.spi.PresetService;
import me.majhrs16.suite.storage.ConfigStorage;
import me.majhrs16.suite.storage.StorageService;

/**
 * Runtime activator of the {@code presets} package.
 *
 * <p>Creates the preset catalog from the module-private storage key space and
 * publishes it as a service. The package does not know config paths or formats:
 * module documents use the active storage backend and a caller supplies a
 * {@link PresetTarget} (for example {@link FilePresetTarget}) when it applies a
 * preset.</p>
 */
public final class PresetsActivator implements ModuleActivator {

    private PresetManager manager;

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("presets")
            .version(SemVer.of(1, 0, 0))
            .contractVersion(SemVer.of(1, 0, 0))
            .jvmRange(17, 0)
            .provide(Capability.of("presets", SemVer.of(1, 0, 0)))
            .build();
    }

    @Override
    public void start(ModuleContext context) {
        StorageService storage = context.services().find(StorageService.class)
            .orElseThrow(() -> new IllegalStateException(
                "presets: StorageService is not available in the module context"));
        ConfigStorage moduleStorage = storage.module("presets");
        manager = new PresetManager(moduleStorage);
        context.services().register(PresetManager.class, manager);
        context.services().register(PresetService.class,
            new DefaultPresetService(manager, storage));
        context.logger().info("Preset catalog ready: " + manager.listAll().size() + " presets");
    }

    @Override
    public void stop() {
        manager = null;
    }
}
