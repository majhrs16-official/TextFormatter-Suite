package me.majhrs16.suite.syncvelocity;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** Authenticated protocol frame with immutable payload and nonce copies. */
public record VelocityFrame(
        VelocityFrameType type,
        boolean request,
        boolean response,
        long timestampMillis,
        UUID envelopeId,
        byte[] nonce,
        byte[] payload) {

    public static final int NONCE_BYTES = 16;
    public static final int MAX_PAYLOAD_BYTES = 16300;

    public VelocityFrame {
        Objects.requireNonNull(type, "type");
        if (request == response) {
            throw new IllegalArgumentException("exactly one of request/response must be set");
        }
        Objects.requireNonNull(envelopeId, "envelopeId");
        Objects.requireNonNull(nonce, "nonce");
        if (nonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("nonce must be 16 bytes");
        }
        Objects.requireNonNull(payload, "payload");
        if (payload.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("payload exceeds limit");
        }
        nonce = nonce.clone();
        payload = payload.clone();
    }

    @Override
    public byte[] nonce() {
        return nonce.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VelocityFrame frame)) {
            return false;
        }
        return type == frame.type
            && request == frame.request
            && response == frame.response
            && timestampMillis == frame.timestampMillis
            && envelopeId.equals(frame.envelopeId)
            && Arrays.equals(nonce, frame.nonce)
            && Arrays.equals(payload, frame.payload);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(type, request, response, timestampMillis, envelopeId);
        result = 31 * result + Arrays.hashCode(nonce);
        result = 31 * result + Arrays.hashCode(payload);
        return result;
    }
}
