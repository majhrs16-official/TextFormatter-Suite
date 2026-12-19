package me.majhrs16.suite.manager.spi;

/**
 * Explicit failure reported by a package-manager implementation.
 *
 * <p>The runtime contract never depends on manager implementation classes;
 * this exception is part of the shared manager SPI.</p>
 */
public class PackageOperationException extends Exception {
    public PackageOperationException(String message) {
        super(message);
    }

    public PackageOperationException(String message, Throwable cause) {
        super(message, cause);
    }
}
