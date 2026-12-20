package me.majhrs16.suite.iflow.vm.rom;

/**
 * Base exception for failures while reading a v4 {@code FLOWROM} image (ADR-047).
 */
public class RomException extends RuntimeException {

    public RomException(String message) {
        super(message);
    }

    public RomException(String message, Throwable cause) {
        super(message, cause);
    }
}
