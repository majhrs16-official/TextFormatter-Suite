package me.majhrs16.suite.storage;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Configuration directory owned by one module.
 *
 * <p>Keys are logical relative names without extension, for example
 * {@code config} or {@code channels/chat.global}. The active backend appends
 * {@code .yml} or {@code .json}; the module never reads the other format.</p>
 */
public interface ConfigStorage {

    /** @return module that owns this storage view. */
    String moduleId();

    /** @return every key in the module directory, sorted. */
    List<String> keys();

    /** @return keys below a directory prefix, sorted; empty when absent. */
    List<String> keys(String prefix);

    /** @return whether a directory prefix exists. */
    boolean hasDirectory(String prefix);

    /** @return whether the canonical file for the key exists. */
    boolean exists(String key);

    /**
     * Reads and caches one document. If the file changed since the last read,
     * the cache is replaced only after a successful decode.
     *
     * @param key logical key
     * @return canonical document
     * @throws StorageException when the file is absent, invalid or stale format
     */
    ConfigDocument read(String key);

    /** @return the document when present, otherwise empty. */
    Optional<ConfigDocument> readIfPresent(String key);

    /**
     * Forces a reload from disk. The previous cached document stays active if
     * the new content is invalid.
     *
     * @param key logical key
     * @return the new canonical document
     * @throws StorageException when the file is absent or invalid
     */
    ConfigDocument reload(String key);

    /**
     * Writes one document atomically and updates the cache only after the move.
     *
     * @param key      logical key
     * @param document canonical document
     * @throws StorageException when writing fails
     */
    void write(String key, ConfigDocument document);

    /**
     * Exports every key to a new directory using another format.
     *
     * @param targetDirectory directory that must not exist yet
     * @param targetFormat    format of the exported files
     * @throws StorageException when the target exists, the conversion is lossy
     *                          or the atomic commit fails
     */
    void exportTo(Path targetDirectory, StorageFormat targetFormat);

    /**
     * Imports a directory into this module, converting to the active format.
     *
     * @param sourceDirectory directory containing only one configuration format
     * @param sourceFormat    format of the source files
     * @throws StorageException when the destination is not empty, the source is
     *                          invalid or the conversion is lossy
     */
    void importFrom(Path sourceDirectory, StorageFormat sourceFormat);
}
