package me.majhrs16.suite.syncvelocity;

/**
 * Explicit failure while loading or validating Velocity federation config.
 *
 * <p>The diagnostic never contains secret material.</p>
 */
public final class VelocityConfigException extends Exception {

    public VelocityConfigException(String message) {
        super(message);
    }

    public VelocityConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
