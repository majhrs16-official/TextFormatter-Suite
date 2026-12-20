package me.majhrs16.suite.api.velocity;

/**
 * Explicit transport failure from a Velocity proxy adapter.
 *
 * <p>An adapter throws this when a frame cannot be handed to Velocity; the
 * engine reports the failure to the caller and never assumes delivery.</p>
 */
public class TransportException extends Exception {

    public TransportException(String message) {
        super(message);
    }

    public TransportException(String message, Throwable cause) {
        super(message, cause);
    }

    public TransportException(Throwable cause) {
        super(cause);
    }
}
