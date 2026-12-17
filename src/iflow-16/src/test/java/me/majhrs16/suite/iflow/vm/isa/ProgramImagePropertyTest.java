package me.majhrs16.suite.iflow.vm.isa;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProgramImagePropertyTest {

    private static final int HEADER_SIZE = 32;
    private static final int TOC_ENTRY_SIZE = 16;
    private static final int HASH_SIZE = 32;

    @Property
    void generatedValidRomParsesAndKeepsHashAndPayload(
            @ForAll("programBodies") byte[] body) throws Exception {
        byte[] rom = image(0x1000, body);

        ProgramImage parsed = ProgramImageParser.parse(rom);

        assertEquals(ProgramImage.CURRENT_FORMAT_VERSION, parsed.formatVersion());
        assertEquals(ProgramImage.CURRENT_ISA_VERSION, parsed.isaVersion());
        assertEquals(ProgramImage.CURRENT_ABI_VERSION, parsed.minAbiVersion());
        assertEquals(ProgramImage.CURRENT_FIRMWARE_VERSION, parsed.minFirmwareVersion());
        assertEquals(0x1000, parsed.entryPoint());
        assertArrayEquals(body, parsed.segments()[0].rawData());
        assertArrayEquals(
            MessageDigest.getInstance("SHA-256")
                .digest(Arrays.copyOf(rom, rom.length - HASH_SIZE)),
            parsed.hash());
    }

    @Property
    void everySingleByteMutationIsRejected(@ForAll("programBodies") byte[] body) throws Exception {
        byte[] rom = image(0x1000, body);

        for (int index = 0; index < rom.length; index++) {
            byte[] mutated = rom.clone();
            mutated[index] ^= 0x5A;

            VmException failure = assertThrows(
                VmException.class,
                () -> ProgramImageParser.parse(mutated),
                "mutation at byte " + index + " must be rejected");

            assertEquals(VmException.Code.INVALID_PROGRAM, failure.code());
        }
    }

    @Property
    void structuredNoiseNeverEscapesAsNonVmException(
            @ForAll("structuredNoise") byte[] data) {
        try {
            ProgramImage parsed = ProgramImageParser.parse(data);
            assertNotNull(parsed);
        } catch (VmException expected) {
            assertEquals(VmException.Code.INVALID_PROGRAM, expected.code());
        }
    }

    @Provide
    Arbitrary<byte[]> programBodies() {
        return Arbitraries.bytes()
            .list()
            .ofMinSize(1)
            .ofMaxSize(64)
            .map(ProgramImagePropertyTest::toArray);
    }

    @Provide
    Arbitrary<byte[]> structuredNoise() {
        return Arbitraries.bytes()
            .list()
            .ofMinSize(64)
            .ofMaxSize(128)
            .map(ProgramImagePropertyTest::toArray)
            .map(data -> {
                data[0] = 'F';
                data[1] = 'L';
                data[2] = 'O';
                data[3] = 'W';
                data[4] = 2;
                data[5] = 2;
                data[6] = 2;
                data[7] = 1;
                data[16] = 'R';
                data[17] = 'O';
                data[18] = 'M';
                data[19] = '2';
                return data;
            });
    }

    private static byte[] toArray(java.util.List<Byte> bytes) {
        byte[] out = new byte[bytes.size()];
        for (int i = 0; i < bytes.size(); i++) {
            out[i] = bytes.get(i);
        }
        return out;
    }

    private static byte[] image(int entryPoint, byte[] body) throws Exception {
        int tocOffset = HEADER_SIZE;
        int payloadStart = tocOffset + TOC_ENTRY_SIZE;
        int payloadSize = payloadStart + body.length;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{'F', 'L', 'O', 'W'});
        out.write(2);
        out.write(2);
        out.write(2);
        out.write(1);
        out.write(entryPoint & 0xFF);
        out.write((entryPoint >> 8) & 0xFF);
        out.write(tocOffset & 0xFF);
        out.write((tocOffset >> 8) & 0xFF);
        out.write(1); // one TOC entry
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(new byte[]{'R', 'O', 'M', '2'});
        writeU32(out, payloadSize);
        out.write(new byte[8]);

        out.write(ProgramSegmentType.PROGRAM.code());
        out.write(ProgramSegment.FLAG_READ | ProgramSegment.FLAG_EXECUTE
            | ProgramSegment.FLAG_USER);
        out.write(0x00);
        out.write(0x10); // virtualAddress 0x1000
        writeU32(out, payloadStart);
        out.write(body.length & 0xFF);
        out.write((body.length >> 8) & 0xFF);
        out.write(body.length & 0xFF);
        out.write((body.length >> 8) & 0xFF);
        out.write(new byte[4]);
        out.writeBytes(body);

        byte[] payload = out.toByteArray();
        out.write(MessageDigest.getInstance("SHA-256").digest(payload));
        return out.toByteArray();
    }

    private static void writeU32(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }
}
