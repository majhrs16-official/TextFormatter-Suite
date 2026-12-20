package me.majhrs16.suite.iflow.vm.rom;

/**
 * The artifact is not a v4 ROM: wrong magic, an iflow-16 {@code .flow}, a
 * retired v3 ROM or a version/field value that this implementation does not speak.
 *
 * <p>An unsupported format is rejected explicitly and is never read through a
 * fallback path.</p>
 */
public final class UnsupportedFormatException extends RomException {

    public UnsupportedFormatException(String message) {
        super(message);
    }
}
