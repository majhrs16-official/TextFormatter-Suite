package me.majhrs16.suite.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import me.majhrs16.suite.api.config.ConfigVersion;
import me.majhrs16.suite.api.spi.PluginLogger;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Bootstrap of the storage backend.
 *
 * <p>{@code config/storage/config.yml} is always YAML and depends on no other
 * configuration file. It is installed on first boot and read again on every
 * startup; an unknown backend fails explicitly.</p>
 */
public final class StorageBootstrap {

    public static final String RELATIVE_PATH = "config/storage/config.yml";

    private static final String DEFAULT_BOOTSTRAP = """
            # Backend de persistencia de configuracion de modulos: yaml o json.
            # Cambiar de backend exige export/import explicito y eliminar el layout anterior.
            backend: yaml
            config-version: 1.0
            """;

    private StorageBootstrap() {
    }

    /** @return canonical bootstrap file. */
    public static Path bootstrapFile(Path dataDir) {
        return dataDir.toAbsolutePath().normalize().resolve(RELATIVE_PATH);
    }

    /**
     * Creates the bootstrap file when it is absent. It never overwrites an
     * existing file.
     *
     * @param dataDir adapter data directory
     * @param logger  diagnostic sink
     * @return whether a new file was written
     */
    public static boolean ensureDefault(Path dataDir, PluginLogger logger) {
        Path file = bootstrapFile(dataDir);
        if (Files.exists(file)) {
            return false;
        }
        StorageFiles.writeAtomically(file, DEFAULT_BOOTSTRAP);
        logger.info("Default file created: " + file);
        return true;
    }

    /**
     * Opens the service, installing the bootstrap default on first boot.
     *
     * @param dataDir adapter data directory
     * @param logger  diagnostic sink
     * @return active storage service
     * @throws StorageException when the bootstrap is invalid or the layout is mixed
     */
    public static StorageService open(Path dataDir, PluginLogger logger) {
        ensureDefault(dataDir, logger);
        return new DefaultStorageService(dataDir, readBackend(dataDir));
    }

    /**
     * Reads the selected backend from the bootstrap file.
     *
     * @param dataDir adapter data directory
     * @return selected format
     * @throws StorageException when the file is absent, invalid or has an unknown backend
     */
    public static StorageFormat readBackend(Path dataDir) {
        Path file = bootstrapFile(dataDir);
        if (!Files.isRegularFile(file)) {
            throw new StorageException(file,
                    "bootstrap de storage ausente; no se elige un backend por defecto");
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new StorageException(file, "no se pudo leer el bootstrap", failure);
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Object root;
        try {
            root = new Yaml(new SafeConstructor(options)).load(text);
        } catch (RuntimeException failure) {
            throw new StorageException(file, "bootstrap YAML inválido: "
                    + failure.getMessage(), failure);
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new StorageException(file, "el bootstrap debe ser un mapa");
        }
        ConfigVersion.require(map, file);
        Object raw = map.get("backend");
        return StorageFormat.parse(raw == null ? null : String.valueOf(raw));
    }
}
