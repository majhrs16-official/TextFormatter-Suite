package me.majhrs16.suite.storage;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Canonical module and key validation for the storage layout. */
final class StoragePaths {

    private static final Pattern MODULE_ID =
            Pattern.compile("[a-z0-9][a-z0-9_-]*");

    private StoragePaths() {
    }

    static String moduleId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new StorageException("id de módulo ausente");
        }
        String id = raw.trim();
        if (!MODULE_ID.matcher(id).matches()) {
            throw new StorageException("id de módulo inválido: '" + raw + "'");
        }
        if (id.equals("suite") || id.equals("storage")) {
            throw new StorageException("directorio reservado por el host/bootstrap: " + id);
        }
        return id;
    }

    static String key(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new StorageException("clave de configuración ausente");
        }
        if (raw.indexOf('\\') >= 0) {
            throw new StorageException("clave de configuración inválida: " + raw);
        }
        String value = raw.trim();
        if (value.endsWith("/") || value.contains("//")) {
            throw new StorageException("clave de configuración inválida: " + raw);
        }
        Path path = path(value, raw);
        String fileName = path.getFileName().toString();
        if (fileName.endsWith(StorageFormat.YAML.extension())
                || fileName.endsWith(StorageFormat.JSON.extension())) {
            throw new StorageException(
                    "la clave no debe incluir extensión; el backend la añade: " + raw);
        }
        return value;
    }

    static String prefix(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return key(raw);
    }

    static String relativeKey(Path root, Path file, StorageFormat format) {
        String relative = root.relativize(file).toString()
                .replace(FileSystems.getDefault().getSeparator(), "/");
        String extension = format.extension();
        if (!relative.endsWith(extension)) {
            throw new StorageException(file, "extensión inesperada; se esperaba " + extension);
        }
        return relative.substring(0, relative.length() - extension.length());
    }

    static boolean isConfigFile(Path file) {
        String name = file.getFileName().toString();
        return name.endsWith(StorageFormat.YAML.extension())
                || name.endsWith(StorageFormat.JSON.extension());
    }

    static StorageFormat formatOf(Path file) {
        String name = file.getFileName().toString();
        if (name.endsWith(StorageFormat.YAML.extension())) {
            return StorageFormat.YAML;
        }
        if (name.endsWith(StorageFormat.JSON.extension())) {
            return StorageFormat.JSON;
        }
        return null;
    }

    private static Path path(String value, String raw) {
        Path path;
        try {
            path = Path.of(value);
        } catch (RuntimeException failure) {
            throw new StorageException("clave de configuración inválida: " + raw);
        }
        if (path.isAbsolute() || path.getNameCount() == 0) {
            throw new StorageException("clave de configuración inválida: " + raw);
        }
        for (Path segment : path) {
            String name = segment.toString();
            if (name.isEmpty() || name.equals(".") || name.equals("..")) {
                throw new StorageException("clave de configuración inválida: " + raw);
            }
        }
        return path;
    }
}
