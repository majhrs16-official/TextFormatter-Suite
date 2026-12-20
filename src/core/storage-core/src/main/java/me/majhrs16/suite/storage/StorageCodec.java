package me.majhrs16.suite.storage;

import java.nio.file.Path;

/**
 * Persistence port for one serialization format.
 *
 * <p>Implementations live in the {@code storage} module. The neutral contract
 * only knows paths and canonical documents; no YAML or JSON type leaks into
 * modules.</p>
 */
public interface StorageCodec {

    /** @return format implemented by this codec. */
    StorageFormat format();

    /**
     * Reads one file.
     *
     * @param source existing file
     * @return canonical document plus source-only constructs
     * @throws StorageException when the file is invalid or not representable
     */
    DecodedDocument read(Path source);

    /**
     * Writes one file.
     *
     * <p>The storage service supplies a temporary path in the destination
     * directory and performs the atomic move afterwards.</p>
     *
     * @param target  destination file
     * @param document canonical document
     * @throws StorageException when serialization fails
     */
    void write(Path target, ConfigDocument document);
}
