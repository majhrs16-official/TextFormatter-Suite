package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.security.Secret;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityFrameCodecTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final byte[] KEY_BYTES = KEY.getBytes(StandardCharsets.UTF_8);
    private static final long NOW = 1_700_000_000_000L;
    private static final UUID ENVELOPE =
        UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final byte[] NONCE = new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};
    private static final String PAYLOAD = "{\"world\":\"a\"}";

    private static VelocityFrameCodec codec(AtomicLong clock) {
        return new VelocityFrameCodec(
            new Secret(KEY), 120_000L, new ReplayGuard(1024), clock::get);
    }

    private static VelocityFrame frame() {
        return new VelocityFrame(VelocityFrameType.REGISTER, true, false, NOW,
            ENVELOPE, NONCE, PAYLOAD.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void goldenFrameBytesAndHeaderLayout() throws Exception {
        AtomicLong clock = new AtomicLong(NOW + 10_000L);
        VelocityFrameCodec codec = codec(clock);
        byte[] encoded = codec.encode(frame());

        assertEquals(97, encoded.length);
        assertEquals(
            "54535631010101000068e5cf8b01000011111111222233334444555555555555000102030405060708090a0b0c0d0e0f0d0000007b22776f726c64223a2261227d7da3f949113bfc86a56f906e29f75f8009b0a59acd02987ac39209a8046a1111",
            HexFormat.of().formatHex(encoded));

        ByteBuffer header = ByteBuffer.wrap(encoded, 0, 52).order(ByteOrder.LITTLE_ENDIAN);
        assertArrayEquals(new byte[]{'T', 'S', 'V', '1'}, java.util.Arrays.copyOfRange(encoded, 0, 4));
        assertEquals(1, encoded[4]);
        assertEquals(1, encoded[5]);
        assertEquals(1, encoded[6]);
        assertEquals(0, encoded[7]);
        assertEquals(NOW, header.getLong(8));
        assertEquals(ENVELOPE.getMostSignificantBits(),
            ByteBuffer.wrap(encoded, 16, 16).order(ByteOrder.BIG_ENDIAN).getLong());
        assertArrayEquals(NONCE, java.util.Arrays.copyOfRange(encoded, 32, 48));
        assertEquals(13, header.getInt(48));

        VelocityFrameCodec.Decoded decoded = assertInstanceOf(
            VelocityFrameCodec.Decoded.class, codec.decode(encoded));
        assertEquals(frame(), decoded.frame());
        assertFalse(decoded.frame().response());
        assertTrue(decoded.frame().request());
    }

    @Test
    void rejectsTamperedHeaderPayloadAndMacSilently() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        VelocityFrameCodec codec = codec(clock);
        byte[] encoded = codec.encode(frame());

        for (int index : new int[]{0, 4, 5, 6, 7, 8, 16, 32, 48, 52, encoded.length - 1}) {
            byte[] mutated = encoded.clone();
            mutated[index] ^= 0x01;
            assertInstanceOf(VelocityFrameCodec.Drop.class, codec.decode(mutated));
        }
        VelocityFrameCodec wrongKey = new VelocityFrameCodec(
            new Secret("ffffffffffffffffffffffffffffffff"),
            120_000L, new ReplayGuard(16), clock::get);
        assertInstanceOf(VelocityFrameCodec.Drop.class, wrongKey.decode(encoded));
        assertInstanceOf(VelocityFrameCodec.Drop.class, codec.decode(new byte[0]));
        assertInstanceOf(VelocityFrameCodec.Drop.class,
            codec.decode(java.util.Arrays.copyOf(encoded, 83)));
        assertInstanceOf(VelocityFrameCodec.Drop.class,
            codec.decode(java.util.Arrays.copyOf(encoded, 19_000)));
    }

    @Test
    void authenticatedVersionMismatchReportsUnsupportedVersionOnlyIfMacValid() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        VelocityFrameCodec codec = codec(clock);
        byte[] base = codec.encode(frame());
        byte[] payload = java.util.Arrays.copyOfRange(base, 52, base.length - 32);

        byte[] version2 = base.clone();
        version2[4] = 2;
        System.arraycopy(mac(version2, payload), 0, version2, version2.length - 32, 32);
        VelocityFrameCodec.Error error = assertInstanceOf(
            VelocityFrameCodec.Error.class, codec.decode(version2));
        assertEquals(VelocityErrorCode.UNSUPPORTED_VERSION, error.code());

        byte[] badMac = version2.clone();
        badMac[badMac.length - 1] ^= 1;
        assertInstanceOf(VelocityFrameCodec.Drop.class, codec.decode(badMac));
    }

    @Test
    void invalidFlagsReservedAndUnknownTypeNeedValidAuthentication() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        byte[] base = codec(clock).encode(frame());
        byte[] payload = java.util.Arrays.copyOfRange(base, 52, base.length - 32);

        assertError(codec(clock), sign(base, payload, 3, 0, 1), VelocityErrorCode.INVALID_FRAME);
        assertError(codec(clock), sign(base, payload, 1, 1, 1), VelocityErrorCode.INVALID_FRAME);
        assertError(codec(clock), sign(base, payload, 1, 0, 99), VelocityErrorCode.INVALID_FRAME);
    }

    @Test
    void timestampOutsideSkewAndReplayAreExplicitAfterAuthentication() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        VelocityFrameCodec codec = codec(clock);
        byte[] stale = codec.encode(new VelocityFrame(VelocityFrameType.WORLD_QUERY,
            true, false, NOW - 120_001L, ENVELOPE, NONCE,
            "{\"world\":\"a\"}".getBytes(StandardCharsets.UTF_8)));
        assertError(codec, stale, VelocityErrorCode.INVALID_FRAME);

        byte[] valid = codec.encode(frame());
        assertInstanceOf(VelocityFrameCodec.Decoded.class, codec.decode(valid));
        assertError(codec, valid, VelocityErrorCode.REPLAY);
    }

    @Test
    void oversizedPayloadIsRejectedBeforeEncodingAndAtDecode() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new VelocityFrame(
            VelocityFrameType.ROUTE, true, false, NOW, ENVELOPE, NONCE,
            new byte[VelocityFrame.MAX_PAYLOAD_BYTES + 1]));

        byte[] base = codec(new AtomicLong(NOW)).encode(frame());
        ByteBuffer.wrap(base, 48, 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(VelocityFrame.MAX_PAYLOAD_BYTES + 1);
        assertInstanceOf(VelocityFrameCodec.Drop.class,
            codec(new AtomicLong(NOW)).decode(base));
    }

    @Test
    void createUsesFreshNonceAndEnvelopeAndCloseInvalidatesCodec() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        VelocityFrameCodec codec = codec(clock);
        VelocityFrame first = codec.create(VelocityFrameType.WORLD_QUERY, true, false,
            "{\"world\":\"a\"}".getBytes(StandardCharsets.UTF_8));
        VelocityFrame second = codec.create(VelocityFrameType.WORLD_QUERY, true, false,
            "{\"world\":\"a\"}".getBytes(StandardCharsets.UTF_8));
        assertFalse(java.util.Arrays.equals(first.nonce(), second.nonce()));
        assertFalse(first.envelopeId().equals(second.envelopeId()));
        byte[] encodedBeforeClose = codec.encode(frame());
        codec.close();
        assertThrows(IllegalStateException.class, () -> codec.encode(first));
        assertInstanceOf(VelocityFrameCodec.Drop.class,
            codec.decode(encodedBeforeClose));
    }

    @Test
    void shortSecretAndReplayOverflowFailExplicitly() {
        assertThrows(IllegalArgumentException.class, () -> new VelocityFrameCodec(
            new Secret("short"), 120_000L, new ReplayGuard(4), System::currentTimeMillis));
        ReplayGuard guard = new ReplayGuard(1);
        assertEquals(null, guard.record(NONCE, 1000, 2000));
        assertEquals(VelocityErrorCode.OVERLOADED,
            guard.record(new byte[16], 1000, 2000));
        assertEquals(null, guard.record(new byte[16], 3001, 2000));
    }

    private static void assertError(VelocityFrameCodec codec, byte[] encoded,
                                    VelocityErrorCode expected) {
        VelocityFrameCodec.Error error = assertInstanceOf(
            VelocityFrameCodec.Error.class, codec.decode(encoded));
        assertEquals(expected, error.code());
    }

    private static byte[] sign(byte[] base, byte[] payload, int flags,
                               int reserved, int type) throws Exception {
        byte[] mutated = base.clone();
        mutated[6] = (byte) flags;
        mutated[7] = (byte) reserved;
        mutated[5] = (byte) type;
        System.arraycopy(mac(mutated, payload), 0, mutated, mutated.length - 32, 32);
        return mutated;
    }

    private static byte[] mac(byte[] encoded, byte[] payload) throws Exception {
        return macHeader(java.util.Arrays.copyOfRange(encoded, 0, 52), payload);
    }

    private static byte[] macHeader(byte[] header, byte[] payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY_BYTES, "HmacSHA256"));
        mac.update("TSV1-AUTH\0".getBytes(StandardCharsets.US_ASCII));
        mac.update(header);
        mac.update(payload);
        return mac.doFinal();
    }
}
