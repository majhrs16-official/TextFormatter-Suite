package me.majhrs16.suite.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.host.config.HostPaths;
import me.majhrs16.suite.storage.StorageBootstrap;
import me.majhrs16.suite.storage.StorageDefaults;
import me.majhrs16.suite.storage.StorageFormat;
import me.majhrs16.suite.storage.StorageService;

/**
 * First-boot installer for the bundled configuration defaults.
 *
 * <p>Host settings are written under {@code config/suite/}; module-owned
 * settings are written under {@code config/<module>/}, the same root that
 * {@code ModuleHost} passes to each activator. Existing canonical files are
 * never overwritten. Module defaults follow the active storage backend; host
 * suite files stay on their YAML contract.</p>
 *
 * <p>Las rutas {@code config/manager/<module>/}, {@code manager/config/<module>/}
 * y las rutas planas en la raíz del data folder no se leen, no se migran y no
 * se eliminan. El instalador solo escribe defaults canónicos ausentes.</p>
 */
public final class DefaultConfigInstaller {

    private static final List<String> CHANNELS =
            List.of("chat.global", "join", "quit", "death", "advancement");

    private DefaultConfigInstaller() {
    }

    /**
     * Installs every bundled default that is missing from its canonical path.
     *
     * @param dataFolder adapter data folder
     * @param resources  resource opener, usually {@code Class::getResourceAsStream}
     * @param logger     diagnostic sink
     */
    public static void install(Path dataFolder, Function<String, InputStream> resources,
                               PluginLogger logger) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(logger, "logger");

        try (StorageService storage = StorageBootstrap.open(dataFolder, logger)) {
            install(resources, logger, "defaults/config.yml",
                    HostPaths.canonicalSuiteConfig(dataFolder));
            install(resources, logger, "defaults/commands.yml",
                    HostPaths.canonicalSuiteCommands(dataFolder));
            install(resources, logger, "defaults/messages.yml",
                    HostPaths.canonicalSuiteMessages(dataFolder));

            for (String name : CHANNELS) {
                installModule(storage, dataFolder, resources, logger,
                        "defaults/channels/" + name + ".yml",
                        "textformatter", "channels/" + name);
            }
            installModule(storage, dataFolder, resources, logger,
                    "defaults/translators/google.yml",
                    "chattranslator", "translators/google");
            installModule(storage, dataFolder, resources, logger,
                    "defaults/sync/discord.yml", "sync-discord", "config");
            installModule(storage, dataFolder, resources, logger,
                    "defaults/sync/websocket.yml", "sync-websocket", "config");
            installModule(storage, dataFolder, resources, logger,
                    "defaults/rules.yml", "iflow-firewall", "rules");
            installModule(storage, dataFolder, resources, logger,
                    "defaults/iflow.yml", "iflow", "config");
            installModule(storage, dataFolder, resources, logger,
                    "defaults/iflow-grants.yml", "iflow", "grants");
        }
    }

    private static void installModule(StorageService storage, Path dataFolder,
                                      Function<String, InputStream> resources,
                                      PluginLogger logger, String resourcePath,
                                      String moduleId, String key) {
        Path canonical = HostPaths.moduleConfigDir(dataFolder, moduleId)
                .resolve(key + storage.backend().extension());
        if (Files.exists(canonical)) {
            return;
        }
        try (InputStream in = resources.apply("/" + resourcePath)) {
            if (in == null) {
                return;
            }
            if (storage.backend() == StorageFormat.YAML) {
                Files.createDirectories(canonical.getParent());
                Files.copy(in, canonical);
                logger.info("Default file created: " + canonical);
            } else {
                StorageDefaults.installYaml(storage, moduleId, key, in,
                        resourcePath, logger);
            }
        } catch (IOException exception) {
            logger.warn("Cannot create " + canonical + ": " + exception.getMessage());
        }
    }

    private static void install(Function<String, InputStream> resources, PluginLogger logger,
                                String resourcePath, Path canonical) {
        if (Files.exists(canonical)) {
            return;
        }
        try (InputStream in = resources.apply("/" + resourcePath)) {
            if (in == null) {
                return;
            }
            Files.createDirectories(canonical.getParent());
            Files.copy(in, canonical);
            logger.info("Default file created: " + canonical);
        } catch (IOException exception) {
            logger.warn("Cannot create " + canonical + ": " + exception.getMessage());
        }
    }

}
