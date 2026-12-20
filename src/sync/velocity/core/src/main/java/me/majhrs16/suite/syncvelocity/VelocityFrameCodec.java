package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.security.Secret;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Binary frame codec for {@code velocity-sync/1}.
 *
 * <p>Header 52 bytes little-endian integers and RFC 4122 UUID, strict UTF-8
 * payload, HMAC-SHA-256 tag over {@code "TSV1-AUTH\0" || header || payload}.
 * Unauthenticated malformed frames are dropped without reply; authenticated
 * violations return explicit protocol error codes.</p>
 */
public final class VelocityFrameCodec implements AutoCloseable {

    public static final byte[] MAGIC = {'T', 'S', 'V', '1'};
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 52;
    public static final int TAG_BYTES = 32;
    public static final int OVERHEAD_BYTES = HEADER_BYTES + TAG_BYTES;
    public static final int MAX_FRAME_BYTES = 16384;
    private static final byte[] AUTH_PREFIX = "TSV1-AUTH\0".getBytes(StandardCharsets.US_ASCII);
    private static final int FLAG_REQUEST = 1;
    private static final int FLAG_RESPONSE = 2;

    private static final SecureRandom RANDOM = new SecureRandom();

    public sealed interface DecodeResult permits Decoded, Drop, Error {
    }

    public record Decoded(VelocityFrame frame) implements DecodeResult {
    }

    /** Unauthenticated/malformed input that must be silently discarded. */
    public record Drop() implements DecodeResult {
    }

    /** Authenticated frame rejected with an explicit protocol error. */
    public record Error(VelocityErrorCode code) implements DecodeResult {
    }

    private final Secret secret;
    private final long clockSkewMillis;
    private final ReplayGuard replayGuard;
    private final LongSupplier clock;
    private volatile boolean closed;

    public VelocityFrameCodec(Secret secret, long clockSkewMillis,
                              ReplayGuard replayGuard, LongSupplier clock) {
        this.secret = Objects.requireNonNull(secret, "secret");
        if (clockSkewMillis <= 0) {
            throw new IllegalArgumentException("clock skew must be positive");
        }
        this.clockSkewMillis = clockSkewMillis;
        this.replayGuard = Objects.requireNonNull(replayGuard, "replayGuard");
        this.clock = Objects.requireNonNull(clock, "clock");
        secret.applyBytes(key -> {
            if (key.length < 32) {
                throw new IllegalArgumentException("secret must be at least 32 UTF-8 bytes");
            }
            return null;
        });
    }

    /** Creates a fresh frame with current time, random UUID and CSPRNG nonce. */
    public VelocityFrame create(VelocityFrameType type, boolean request,
                                boolean response, byte[] payload) {
        byte[] nonce = new byte[VelocityFrame.NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        return new VelocityFrame(
            type, request, response, clock.getAsLong(), UUID.randomUUID(), nonce, payload);
    }

    public byte[] encode(VelocityFrame frame) {
        ensureOpen();
        Objects.requireNonNull(frame, "frame");
        byte[] header = encodeHeader(
            frame.type(), frame.request(), frame.response(), frame.timestampMillis(),
            frame.envelopeId(), frame.nonce(), frame.payload().length);
        byte[] payload = frame.payload();
        byte[] mac = computeMac(header, payload);
        byte[] encoded = new byte[OVERHEAD_BYTES + payload.length];
        System.arraycopy(header, 0, encoded, 0, HEADER_BYTES);
        System.arraycopy(payload, 0, encoded, HEADER_BYTES, payload.length);
        System.arraycopy(mac, 0, encoded, HEADER_BYTES + payload.length, TAG_BYTES);
        Arrays.fill(mac, (byte) 0);
        return encoded;
    }

    public DecodeResult decode(byte[] encoded) {
        if (closed || encoded == null) {
            return new Drop();
        }
        if (encoded.length < OVERHEAD_BYTES || encoded.length > MAX_FRAME_BYTES) {
            return new Drop();
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (encoded[i] != MAGIC[i]) {
                return new Drop();
            }
        }
        ByteBuffer headerView = ByteBuffer.wrap(encoded, 0, HEADER_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
        long payloadLength = Integer.toUnsignedLong(
            ByteBuffer.wrap(encoded, 48, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        if (payloadLength > VelocityFrame.MAX_PAYLOAD_BYTES
                || encoded.length != OVERHEAD_BYTES + payloadLength) {
            return new Drop();
        }
        byte[] payload = Arrays.copyOfRange(
            encoded, HEADER_BYTES, HEADER_BYTES + (int) payloadLength);
        byte[] expectedMac = computeMac(
            Arrays.copyOfRange(encoded, 0, HEADER_BYTES), payload);
        byte[] providedMac = Arrays.copyOfRange(
            encoded, HEADER_BYTES + (int) payloadLength, encoded.length);
        boolean authenticated;
        try {
            authenticated = MessageDigest.isEqual(expectedMac, providedMac);
        } finally {
            Arrays.fill(expectedMac, (byte) 0);
        }
        if (!authenticated) {
            return new Drop();
        }
        int version = Byte.toUnsignedInt(encoded[4]);
        if (version != VERSION) {
            return new Error(VelocityErrorCode.UNSUPPORTED_VERSION);
        }
        int reserved = Byte.toUnsignedInt(encoded[7]);
        int flags = Byte.toUnsignedInt(encoded[6]);
        VelocityFrameType type = VelocityFrameType.fromWire(Byte.toUnsignedInt(encoded[5]));
        if (reserved != 0 || type == null) {
            return new Error(VelocityErrorCode.INVALID_FRAME);
        }
        boolean request = (flags & FLAG_REQUEST) != 0;
        boolean response = (flags & FLAG_RESPONSE) != 0;
        if ((flags & ~(FLAG_REQUEST | FLAG_RESPONSE)) != 0 || request == response) {
            return new Error(VelocityErrorCode.INVALID_FRAME);
        }
        headerView.position(8);
        long timestamp = headerView.getLong();
        ByteBuffer uuidView = ByteBuffer.wrap(encoded, 16, 16).order(ByteOrder.BIG_ENDIAN);
        UUID envelopeId = new UUID(uuidView.getLong(), uuidView.getLong());
        byte[] nonce = Arrays.copyOfRange(encoded, 32, 48);
        long now = clock.getAsLong();
        if (timestamp < 0 || now < 0) {
            return new Error(VelocityErrorCode.INVALID_FRAME);
        }
        long delta = timestamp >= now ? timestamp - now : now - timestamp;
        if (delta < 0 || delta > clockSkewMillis) {
            return new Error(VelocityErrorCode.INVALID_FRAME);
        }
        long replayTtl = Math.multiplyExact(clockSkewMillis, 2L) + 60_000L;
        VelocityErrorCode replayError = replayGuard.record(nonce, now, replayTtl);
        if (replayError != null) {
            return new Error(replayError);
        }
        return new Decoded(new VelocityFrame(
            type, request, response, timestamp, envelopeId, nonce, payload));
    }

    public void clearReplayCache() {
        replayGuard.clear();
    }

    @Override
    public void close() {
        closed = true;
        replayGuard.clear();
        secret.close();
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("codec is closed");
        }
    }

    private static byte[] encodeHeader(
            VelocityFrameType type, boolean request, boolean response,
            long timestampMillis, UUID envelopeId, byte[] nonce, int payloadLength) {
        if (type == null || request == response || envelopeId == null) {
            throw new IllegalArgumentException("invalid frame header");
        }
        if (nonce == null || nonce.length != VelocityFrame.NONCE_BYTES) {
            throw new IllegalArgumentException("nonce must be 16 bytes");
        }
        if (timestampMillis < 0 || payloadLength < 0
                || payloadLength > VelocityFrame.MAX_PAYLOAD_BYTES
                || OVERHEAD_BYTES + payloadLength > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("frame exceeds protocol limits");
        }
        ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        out.put(MAGIC);
        out.put((byte) VERSION);
        out.put((byte) type.wireValue());
        out.put((byte) ((request ? FLAG_REQUEST : 0) | (response ? FLAG_RESPONSE : 0)));
        out.put((byte) 0);
        out.putLong(timestampMillis);
        byte[] uuid = new byte[16];
        ByteBuffer uuidView = ByteBuffer.wrap(uuid).order(ByteOrder.BIG_ENDIAN);
        uuidView.putLong(envelopeId.getMostSignificantBits());
        uuidView.putLong(envelopeId.getLeastSignificantBits());
        out.put(uuid);
        out.put(nonce);
        out.putInt(payloadLength);
        return out.array();
    }

    private byte[] computeMac(byte[] header, byte[] payload) {
        return secret.applyBytes(key -> {
            if (key.length < 32) {
                throw new IllegalStateException("secret is too short");
            }
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
                mac.update(AUTH_PREFIX);
                mac.update(header);
                mac.update(payload);
                return mac.doFinal();
            } catch (GeneralSecurityException error) {
                throw new IllegalStateException("HMAC-SHA-256 unavailable", error);
            }
        });
    }
}
