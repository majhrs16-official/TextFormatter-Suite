package me.majhrs16.suite.syncvelocity;

/** Explicit envelope validation failure with protocol error code. */
public final class VelocityPayloadException extends Exception {

    private final VelocityErrorCode code;

    public VelocityPayloadException(VelocityErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public VelocityErrorCode code() {
        return code;
    }
}
