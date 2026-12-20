package me.majhrs16.suite.storage;

import java.nio.file.Path;

/**
 * Explicit failure of the configuration storage contract.
 *
 * <p>Storage never degrades an unreadable file, an unsupported backend or a
 * construct that the target format cannot represent into an empty value or a
 * silent fallback. The failing source is kept for diagnostics.</p>
 */
public final class StorageException extends RuntimeException {

    private final Path source;

    public StorageException(String message) {
        this(null, message, null);
    }

    public StorageException(String message, Throwable cause) {
        this(null, message, cause);
    }

    public StorageException(Path source, String message) {
        this(source, message, null);
    }

    public StorageException(Path source, String message, Throwable cause) {
        super(source == null ? message : source + ": " + message, cause);
        this.source = source;
    }

    /** @return the offending file, or {@code null} when it is not file-scoped. */
    public Path source() {
        return source;
    }
}
