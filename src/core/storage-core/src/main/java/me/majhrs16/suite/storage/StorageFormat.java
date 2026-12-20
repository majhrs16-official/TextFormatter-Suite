package me.majhrs16.suite.storage;

import java.util.Locale;

/**
 * Serialization backend selected for one installation.
 *
 * <p>The active backend owns the file extension under every module directory:
 * {@code .yml} for YAML and {@code .json} for JSON. A module never chooses the
 * format; it asks the storage service for a logical key.</p>
 */
public enum StorageFormat {

    YAML("yaml", ".yml"),
    JSON("json", ".json");

    private final String id;
    private final String extension;

    StorageFormat(String id, String extension) {
        this.id = id;
        this.extension = extension;
    }

    /** @return the bootstrap identifier, for example {@code yaml}. */
    public String id() {
        return id;
    }

    /** @return the canonical file extension, including the dot. */
    public String extension() {
        return extension;
    }

    /**
     * Parses a bootstrap backend identifier.
     *
     * @param raw value read from {@code config/storage/config.yml}
     * @return the matching format
     * @throws StorageException when the identifier is absent or unknown
     */
    public static StorageFormat parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new StorageException("backend de storage ausente");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (StorageFormat format : values()) {
            if (format.id.equals(normalized)) {
                return format;
            }
        }
        throw new StorageException("backend de storage desconocido: '" + raw.trim() + "'");
    }

    /** @return the extension of the other format. */
    public String otherExtension() {
        return this == YAML ? JSON.extension : YAML.extension;
    }
}
