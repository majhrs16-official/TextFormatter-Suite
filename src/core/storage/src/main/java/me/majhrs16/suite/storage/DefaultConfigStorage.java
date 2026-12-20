package me.majhrs16.suite.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Module-scoped configuration directory backed by one active codec. */
final class DefaultConfigStorage implements ConfigStorage {

    private final String moduleId;
    private final Path directory;
    private final StorageFormat format;
    private final Map<StorageFormat, StorageCodec> codecs;
    private final Map<String, CachedDocument> cache = new ConcurrentHashMap<>();

    DefaultConfigStorage(String moduleId, Path directory, StorageFormat format,
                         Map<StorageFormat, StorageCodec> codecs) {
        this.moduleId = moduleId;
        this.directory = directory;
        this.format = format;
        this.codecs = codecs;
    }

    @Override
    public String moduleId() {
        return moduleId;
    }

    @Override
    public List<String> keys() {
        return keys("");
    }

    @Override
    public List<String> keys(String prefix) {
        String normalized = StoragePaths.prefix(prefix);
        Path root = normalized.isEmpty() ? directory : directory.resolve(normalized);
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                if (!StoragePaths.isConfigFile(file)) {
                    return;
                }
                StorageFormat actual = StoragePaths.formatOf(file);
                if (actual != format) {
                    throw new StorageException(file,
                            "archivo del backend " + actual.id()
                                    + " en una instalación " + format.id());
                }
                result.add(StoragePaths.relativeKey(directory, file, format));
            });
        } catch (IOException failure) {
            throw new StorageException(directory, "no se pudo listar la configuración", failure);
        }
        Collections.sort(result);
        return List.copyOf(result);
    }

    @Override
    public boolean hasDirectory(String prefix) {
        String normalized = StoragePaths.prefix(prefix);
        return Files.isDirectory(normalized.isEmpty() ? directory : directory.resolve(normalized));
    }

    @Override
    public boolean exists(String key) {
        String normalized = StoragePaths.key(key);
        Path canonical = activePath(normalized);
        ensureNoForeignFile(normalized);
        return Files.isRegularFile(canonical);
    }

    @Override
    public ConfigDocument read(String key) {
        return decoded(key).document();
    }

    @Override
    public Optional<ConfigDocument> readIfPresent(String key) {
        String normalized = StoragePaths.key(key);
        ensureNoForeignFile(normalized);
        if (!Files.isRegularFile(activePath(normalized))) {
            return Optional.empty();
        }
        return Optional.of(read(normalized));
    }

    @Override
    public ConfigDocument reload(String key) {
        String normalized = StoragePaths.key(key);
        Path file = requireFile(normalized);
        DecodedDocument decoded = codec().read(file);
        cache.put(normalized, new CachedDocument(
                decoded.document(), decoded.yamlOnlyConstructs(), stamp(file)));
        return decoded.document();
    }

    @Override
    public void write(String key, ConfigDocument document) {
        Objects.requireNonNull(document, "document");
        String normalized = StoragePaths.key(key);
        Path target = activePath(normalized);
        ensureNoForeignFile(normalized);
        Path temp = StorageFiles.temporarySibling(target);
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            codec().write(temp, document);
            if (!Files.isRegularFile(temp)) {
                throw new StorageException(target, "el codec no creó el archivo temporal");
            }
            StorageFiles.atomicMove(temp, target);
            cache.put(normalized, new CachedDocument(document, Set.of(), stamp(target)));
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo preparar la escritura", failure);
        } finally {
            StorageFiles.deleteQuietly(temp);
        }
    }

    @Override
    public void exportTo(Path targetDirectory, StorageFormat targetFormat) {
        Objects.requireNonNull(targetDirectory, "targetDirectory");
        Objects.requireNonNull(targetFormat, "targetFormat");
        Path target = targetDirectory.toAbsolutePath().normalize();
        if (Files.exists(target)) {
            throw new StorageException(target,
                    "el destino de exportación ya existe; se exige una ruta nueva");
        }

        Map<String, DecodedDocument> documents = new LinkedHashMap<>();
        for (String key : keys()) {
            DecodedDocument decoded = decoded(key);
            if (targetFormat == StorageFormat.JSON && !decoded.jsonPortable()) {
                throw new StorageException(target,
                        "no se puede exportar " + key + " a JSON: "
                                + String.join(", ", decoded.yamlOnlyConstructs()));
            }
            documents.put(key, decoded);
        }

        Path parent = target.getParent();
        Path staging = (parent == null ? Path.of(".") : parent)
                .resolve("." + target.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.createDirectories(staging);
            for (Map.Entry<String, DecodedDocument> entry : documents.entrySet()) {
                Path file = staging.resolve(entry.getKey() + targetFormat.extension());
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                codecs.get(targetFormat).write(file, entry.getValue().document());
            }
            if (parent != null) {
                Files.createDirectories(parent);
            }
            StorageFiles.atomicMove(staging, target);
        } catch (IOException failure) {
            throw new StorageException(target, "no se pudo preparar la exportación", failure);
        } finally {
            StorageFiles.deleteTree(staging);
        }
    }

    @Override
    public void importFrom(Path sourceDirectory, StorageFormat sourceFormat) {
        Objects.requireNonNull(sourceDirectory, "sourceDirectory");
        Objects.requireNonNull(sourceFormat, "sourceFormat");
        Path source = sourceDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(source)) {
            throw new StorageException(source, "el origen de importación no es un directorio");
        }
        if (source.equals(directory.toAbsolutePath().normalize())) {
            throw new StorageException(source,
                    "origen y destino de importación no pueden ser el mismo directorio");
        }

        Map<String, DecodedDocument> documents = readExternal(source, sourceFormat);
        if (format == StorageFormat.JSON) {
            for (Map.Entry<String, DecodedDocument> entry : documents.entrySet()) {
                if (!entry.getValue().jsonPortable()) {
                    throw new StorageException(source,
                            "no se puede importar " + entry.getKey() + " a JSON: "
                                    + String.join(", ", entry.getValue().yamlOnlyConstructs()));
                }
            }
        }

        if (Files.exists(directory)) {
            if (!Files.isDirectory(directory)) {
                throw new StorageException(directory, "el destino no es un directorio");
            }
            try (var stream = Files.list(directory)) {
                if (stream.findAny().isPresent()) {
                    throw new StorageException(directory,
                            "el destino de importación no está vacío; nada se sobrescribe");
                }
            } catch (IOException failure) {
                throw new StorageException(directory, "no se pudo comprobar el destino", failure);
            }
        }

        Path parent = directory.getParent();
        Path staging = (parent == null ? Path.of(".") : parent)
                .resolve("." + directory.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.createDirectories(staging);
            for (Map.Entry<String, DecodedDocument> entry : documents.entrySet()) {
                Path file = staging.resolve(entry.getKey() + format.extension());
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                codec().write(file, entry.getValue().document());
            }
            if (Files.exists(directory)) {
                Files.delete(directory);
            }
            StorageFiles.atomicMove(staging, directory);
            cache.clear();
        } catch (IOException failure) {
            throw new StorageException(directory, "no se pudo preparar la importación", failure);
        } finally {
            StorageFiles.deleteTree(staging);
        }
    }

    private Map<String, DecodedDocument> readExternal(Path source, StorageFormat sourceFormat) {
        Map<String, DecodedDocument> documents = new LinkedHashMap<>();
        try (var stream = Files.walk(source)) {
            stream.filter(Files::isRegularFile)
                    .filter(StoragePaths::isConfigFile)
                    .sorted()
                    .forEach(file -> {
                        StorageFormat actual = StoragePaths.formatOf(file);
                        if (actual != sourceFormat) {
                            throw new StorageException(file,
                                    "origen mixto: se esperaba " + sourceFormat.id()
                                            + " y se encontró " + actual.id());
                        }
                        String key = StoragePaths.relativeKey(source, file, sourceFormat);
                        documents.put(key, codecs.get(sourceFormat).read(file));
                    });
        } catch (IOException failure) {
            throw new StorageException(source, "no se pudo leer el origen", failure);
        }
        if (documents.isEmpty()) {
            throw new StorageException(source, "el origen no contiene archivos de configuración");
        }
        return documents;
    }

    private DecodedDocument decoded(String key) {
        String normalized = StoragePaths.key(key);
        Path file = requireFile(normalized);
        CachedDocument cached = cache.get(normalized);
        FileStamp current = stamp(file);
        if (cached != null && cached.stamp().equals(current)) {
            return new DecodedDocument(cached.document(), cached.yamlOnlyConstructs());
        }
        DecodedDocument decoded = codec().read(file);
        cache.put(normalized, new CachedDocument(
                decoded.document(), decoded.yamlOnlyConstructs(), stamp(file)));
        return decoded;
    }

    private Path requireFile(String key) {
        Path file = activePath(key);
        ensureNoForeignFile(key);
        if (!Files.isRegularFile(file)) {
            throw new StorageException(file, "archivo de configuración no encontrado");
        }
        return file;
    }

    private Path activePath(String key) {
        return directory.resolve(key + format.extension());
    }

    private void ensureNoForeignFile(String key) {
        Path foreign = directory.resolve(key + format.otherExtension());
        if (Files.exists(foreign)) {
            throw new StorageException(foreign,
                    "archivo del backend " + format.otherExtension()
                            + " en una instalación " + format.id()
                            + "; no se lee ni se migra en runtime");
        }
    }

    private StorageCodec codec() {
        return codecs.get(format);
    }

    private static FileStamp stamp(Path file) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    file, BasicFileAttributes.class);
            return new FileStamp(attributes.lastModifiedTime().toMillis(), attributes.size());
        } catch (IOException failure) {
            throw new StorageException(file, "no se pudo inspeccionar el archivo", failure);
        }
    }

    private record FileStamp(long modifiedAt, long size) {
    }

    private record CachedDocument(ConfigDocument document, Set<String> yamlOnlyConstructs,
                                  FileStamp stamp) {
    }
}
