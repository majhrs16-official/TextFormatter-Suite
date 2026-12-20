package me.majhrs16.suite.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Installation storage service with exactly one active backend. */
public final class DefaultStorageService implements StorageService {

    private final Path dataDir;
    private final Path configRoot;
    private final StorageFormat backend;
    private final Map<StorageFormat, StorageCodec> codecs = new EnumMap<>(StorageFormat.class);
    private final Map<String, ConfigStorage> modules = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public DefaultStorageService(Path dataDir, StorageFormat backend) {
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir")
                .toAbsolutePath().normalize();
        this.configRoot = this.dataDir.resolve("config");
        this.backend = Objects.requireNonNull(backend, "backend");
        codecs.put(StorageFormat.YAML, new YamlConfigCodec());
        codecs.put(StorageFormat.JSON, new JsonConfigCodec());
        verifyLayout();
    }

    @Override
    public StorageFormat backend() {
        return backend;
    }

    @Override
    public ConfigStorage module(String moduleId) {
        ensureOpen();
        String id = StoragePaths.moduleId(moduleId);
        return modules.computeIfAbsent(id, key -> new DefaultConfigStorage(
                key, configRoot.resolve(key), backend, codecs));
    }

    @Override
    public Path dataDir() {
        return dataDir;
    }

    @Override
    public void verifyLayout() {
        if (!Files.isDirectory(configRoot)) {
            return;
        }
        try (var directories = Files.newDirectoryStream(configRoot)) {
            for (Path directory : directories) {
                if (!Files.isDirectory(directory)) {
                    continue;
                }
                String name = directory.getFileName().toString();
                if (name.equals("suite") || name.equals("storage")) {
                    continue;
                }
                try (var files = Files.walk(directory)) {
                    files.filter(Files::isRegularFile)
                            .filter(StoragePaths::isConfigFile)
                            .forEach(file -> {
                                StorageFormat actual = StoragePaths.formatOf(file);
                                if (actual != backend) {
                                    throw new StorageException(file,
                                            "archivo del backend " + actual.id()
                                                    + " en una instalación " + backend.id()
                                                    + "; exporta/importa de forma explícita "
                                                    + "o elimina el layout anterior");
                                }
                            });
                }
            }
        } catch (IOException failure) {
            throw new StorageException(configRoot,
                    "no se pudo verificar el layout de configuración", failure);
        }
    }

    @Override
    public void close() {
        closed = true;
        modules.clear();
    }

    private void ensureOpen() {
        if (closed) {
            throw new StorageException("el servicio de storage ya está cerrado");
        }
    }
}
