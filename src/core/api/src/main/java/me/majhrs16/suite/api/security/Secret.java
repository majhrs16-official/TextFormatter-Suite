package me.majhrs16.suite.api.security;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Function;

/**
 * Sensitive text kept in a mutable {@code char[]} instead of a {@code String}.
 *
 * <p>Comparisons are constant-time and byte material is exposed only inside
 * {@link #applyBytes(Function)}; both temporary buffers are zeroed before the
 * call returns. {@link #close()} clears the stored material and turns every
 * later operation into an explicit failure (ADR-003 §4).</p>
 */
public final class Secret implements AutoCloseable {

    private final char[] value;
    private boolean closed;

    public Secret(String material) {
        Objects.requireNonNull(material, "material");
        if (material.isBlank()) {
            throw new IllegalArgumentException("secret must not be blank");
        }
        this.value = material.toCharArray();
    }

    private Secret() {
        this.value = new char[0];
    }

    /** @return a secret with no material; used when auth is disabled */
    public static Secret empty() {
        return new Secret();
    }

    /**
     * @return a secret when {@code material} is non-null and non-blank, or an
     *         empty secret otherwise
     */
    public static Secret ofNullable(String material) {
        return material == null || material.isBlank()
            ? empty()
            : new Secret(material);
    }

    /** @return {@code true} while this secret holds material */
    public synchronized boolean isPresent() {
        return !closed && value.length > 0;
    }

    /**
     * Compares a candidate against this secret in constant time.
     *
     * @return {@code false} when absent, closed or different
     */
    public synchronized boolean matches(String candidate) {
        if (!isPresent() || candidate == null) {
            return false;
        }
        byte[] expected = encode();
        byte[] actual = candidate.getBytes(StandardCharsets.UTF_8);
        try {
            return MessageDigest.isEqual(expected, actual);
        } finally {
            Arrays.fill(expected, (byte) 0);
            Arrays.fill(actual, (byte) 0);
        }
    }

    /**
     * Runs an operation over a temporary UTF-8 copy of the secret. The copy is
     * zeroed before this method returns or throws.
     */
    public synchronized <T> T applyBytes(Function<byte[], T> operation) {
        Objects.requireNonNull(operation, "operation");
        if (!isPresent()) {
            throw new IllegalStateException("secret is not available");
        }
        byte[] bytes = encode();
        try {
            return operation.apply(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Constant-time comparison of two candidate strings. */
    public static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        byte[] leftBytes = left.getBytes(StandardCharsets.UTF_8);
        byte[] rightBytes = right.getBytes(StandardCharsets.UTF_8);
        try {
            return MessageDigest.isEqual(leftBytes, rightBytes);
        } finally {
            Arrays.fill(leftBytes, (byte) 0);
            Arrays.fill(rightBytes, (byte) 0);
        }
    }

    private byte[] encode() {
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(value));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            if (encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
            return bytes;
        } catch (CharacterCodingException invalid) {
            throw new IllegalStateException("secret is not valid UTF-8", invalid);
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            Arrays.fill(value, '\0');
            closed = true;
        }
    }

    @Override
    public String toString() {
        return "Secret[REDACTED]";
    }
}
