package me.majhrs16.suite.storage;

import java.nio.file.Path;

/**
 * Installation-wide storage service consumed by the runtime and modules.
 *
 * <p>Exactly one backend is active. The service resolves canonical module
 * directories under {@code config/<module>/} and rejects a layout that still
 * contains files from another backend.</p>
 */
public interface StorageService extends AutoCloseable {

    /** @return active backend. */
    StorageFormat backend();

    /**
     * Returns the storage view for one module, creating it lazily.
     *
     * @param moduleId module identifier
     * @return module-scoped storage
     * @throws StorageException when the id is reserved or invalid
     */
    ConfigStorage module(String moduleId);

    /** @return adapter data directory. */
    Path dataDir();

    /**
     * Rejects mixed YAML/JSON files under every module directory.
     *
     * @throws StorageException when the canonical layout is mixed
     */
    void verifyLayout();

    /** Releases cached documents and rejects later use. */
    @Override
    void close();
}
