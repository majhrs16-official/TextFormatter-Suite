package me.majhrs16.suite.iflow.vm.memory.v3;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import me.majhrs16.suite.iflow.vm.isa.v3.MemoryFault;

/**
 * Physical address space of the v3 machine.
 *
 * <p>The map is fixed by ADR-037 §5.2: ROM in {@code 0x0000_0000}, MMIO in
 * {@code 0x0100_0000}, and RAM from {@code 0x0200_0000}. The implementation is
 * sparse: RAM frames are allocated on the first write, so a 64 MiB VM does not
 * reserve a flat 64 MiB array. MMIO is never handled here; the bus decodes it
 * before the MMU and before this store.</p>
 *
 * <p>This class deliberately knows nothing about virtual memory, CPU privilege
 * or devices. It reports {@link MemoryFault} with the physical address and lets
 * the MMU translate the cause and the bad address to the virtual side.</p>
 */
public final class PhysicalMemory {

    public static final int PAGE_SIZE = 4096;
    public static final int PAGE_MASK = PAGE_SIZE - 1;
    public static final int PAGE_SHIFT = 12;

    public static final int ROM_BASE = 0x0000_0000;
    public static final int ROM_WINDOW_SIZE = 0x0100_0000;
    public static final int BIOS_BASE = 0x00F0_0000;
    public static final int BIOS_END = 0x0100_0000;
    public static final int BIOS_WINDOW_SIZE = BIOS_END - BIOS_BASE;
    public static final int PROGRAM_ROM_WINDOW_SIZE = BIOS_BASE;
    public static final int MMIO_BASE = 0x0100_0000;
    public static final int MMIO_END = 0x0200_0000;
    public static final int RAM_BASE = 0x0200_0000;

    public static final int MIN_RAM_SIZE = 16 * 1024 * 1024;
    public static final int MAX_RAM_SIZE = 1024 * 1024 * 1024;

    private final byte[] programRom;
    private final int programRomMappedSize;
    private final byte[] bios;
    private final int biosMappedSize;
    private final int ramSize;
    private final long ramEnd;
    private volatile Map<Integer, byte[]> sharedFrames;
    private final Map<Integer, byte[]> ramFrames = new ConcurrentHashMap<>();

    public PhysicalMemory(byte[] programRom, byte[] bios, int ramSize) {
        Objects.requireNonNull(programRom, "programRom");
        Objects.requireNonNull(bios, "bios");
        if (programRom.length > PROGRAM_ROM_WINDOW_SIZE) {
            throw new IllegalArgumentException("program ROM exceeds the 15 MiB data window");
        }
        if (bios.length > BIOS_WINDOW_SIZE) {
            throw new IllegalArgumentException("BIOS exceeds the 1 MiB XIP window");
        }
        if (ramSize < MIN_RAM_SIZE || ramSize > MAX_RAM_SIZE) {
            throw new IllegalArgumentException("RAM size must be 16 MiB..1 GiB");
        }
        this.programRom = programRom.clone();
        this.programRomMappedSize = roundUpToPage(programRom.length);
        this.bios = bios.clone();
        this.biosMappedSize = roundUpToPage(bios.length);
        this.ramSize = ramSize;
        this.ramEnd = Integer.toUnsignedLong(RAM_BASE) + ramSize;
        this.sharedFrames = Map.of();
    }

    public PhysicalMemory(byte[] programRom, int ramSize) {
        this(programRom, new byte[0], ramSize);
    }

    private PhysicalMemory(byte[] programRom, int programRomMappedSize,
                           byte[] bios, int biosMappedSize, int ramSize,
                           Map<Integer, byte[]> sharedFrames) {
        this.programRom = programRom;
        this.programRomMappedSize = programRomMappedSize;
        this.bios = bios;
        this.biosMappedSize = biosMappedSize;
        this.ramSize = ramSize;
        this.ramEnd = Integer.toUnsignedLong(RAM_BASE) + ramSize;
        this.sharedFrames = sharedFrames;
    }

    public byte[] programRomBytes() {
        return programRom.clone();
    }

    public byte[] biosBytes() {
        return bios.clone();
    }

    public int romSize() {
        return programRom.length;
    }

    public int programRomMappedSize() {
        return programRomMappedSize;
    }

    public int biosSize() {
        return bios.length;
    }

    public int biosMappedSize() {
        return biosMappedSize;
    }

    public int ramSize() {
        return ramSize;
    }

    public long ramEnd() {
        return ramEnd;
    }

    public boolean isProgramRom(int address) {
        return Integer.compareUnsigned(address, ROM_BASE) >= 0
                && Integer.compareUnsigned(address, ROM_BASE + programRomMappedSize) < 0;
    }

    public boolean isBios(int address) {
        return Integer.compareUnsigned(address, BIOS_BASE) >= 0
                && Integer.compareUnsigned(address, BIOS_BASE + biosMappedSize) < 0;
    }

    public boolean isRom(int address) {
        return isProgramRom(address) || isBios(address);
    }

    public boolean isRam(int address) {
        return Integer.compareUnsigned(address, RAM_BASE) >= 0
                && Integer.toUnsignedLong(address) < ramEnd;
    }

    public boolean isMmio(int address) {
        return Integer.compareUnsigned(address, MMIO_BASE) >= 0
                && Integer.compareUnsigned(address, MMIO_END) < 0;
    }

    public boolean isMapped(int address) {
        return isRom(address) || isRam(address);
    }

    public int readByte(int address) {
        if (isProgramRom(address)) {
            return readProgramRomByte(address - ROM_BASE);
        }
        if (isBios(address)) {
            return readBiosByte(address - BIOS_BASE);
        }
        if (isRam(address)) {
            byte[] frame = frameForRead(address);
            if (frame == null) {
                return 0;
            }
            synchronized (frame) {
                return frame[address & PAGE_MASK] & 0xFF;
            }
        }
        throw MemoryFault.busError(address, "physical read outside ROM/RAM");
    }

    public void writeByte(int address, int value) {
        if (isBios(address)) {
            throw MemoryFault.store(address, "physical BIOS XIP window is read-only");
        }
        if (isProgramRom(address)) {
            throw MemoryFault.store(address, "physical program ROM is read-only");
        }
        if (isRam(address)) {
            byte[] frame = frameForWrite(address);
            synchronized (frame) {
                frame[address & PAGE_MASK] = (byte) value;
            }
            return;
        }
        throw MemoryFault.busError(address, "physical write outside RAM");
    }

    /**
     * Reads one aligned 32-bit word without tearing.
     *
     * <p>The v3 bus promises sequentially consistent aligned 32-bit accesses. A
     * byte loop would let two cores observe a mixed value; this method locks the
     * RAM frame while it assembles the four bytes. ROM is immutable.</p>
     */
    public int readWord(int address) {
        checkWordAlignment(address);
        if (isRom(address)) {
            return readByte(address)
                    | (readByte(address + 1) << 8)
                    | (readByte(address + 2) << 16)
                    | (readByte(address + 3) << 24);
        }
        if (isRam(address)) {
            byte[] frame = frameForRead(address);
            if (frame == null) {
                return 0;
            }
            synchronized (frame) {
                int offset = address & PAGE_MASK;
                return (frame[offset] & 0xFF)
                        | ((frame[offset + 1] & 0xFF) << 8)
                        | ((frame[offset + 2] & 0xFF) << 16)
                        | ((frame[offset + 3] & 0xFF) << 24);
            }
        }
        throw MemoryFault.busError(address, "physical read outside ROM/RAM");
    }

    /**
     * Writes one aligned 32-bit word without tearing.
     */
    public void writeWord(int address, int value) {
        checkWordAlignment(address);
        if (isBios(address)) {
            throw MemoryFault.store(address, "physical BIOS XIP window is read-only");
        }
        if (isProgramRom(address)) {
            throw MemoryFault.store(address, "physical program ROM is read-only");
        }
        if (isRam(address)) {
            byte[] frame = frameForWrite(address);
            synchronized (frame) {
                int offset = address & PAGE_MASK;
                frame[offset] = (byte) value;
                frame[offset + 1] = (byte) (value >>> 8);
                frame[offset + 2] = (byte) (value >>> 16);
                frame[offset + 3] = (byte) (value >>> 24);
            }
            return;
        }
        throw MemoryFault.busError(address, "physical write outside RAM");
    }

    /**
     * Copies bytes into RAM, as the loader does with a program segment.
     */
    public void load(int address, byte[] source, int offset, int length) {
        Objects.requireNonNull(source, "source");
        if (offset < 0 || length < 0 || offset > source.length - length) {
            throw new IllegalArgumentException("invalid source range");
        }
        for (int index = 0; index < length; index++) {
            long target = Integer.toUnsignedLong(address) + index;
            if (target > 0xFFFF_FFFFL) {
                throw MemoryFault.busError(address, "load crosses the 32-bit space");
            }
            writeByte((int) target, source[offset + index] & 0xFF);
        }
    }

    public byte[] read(int address, int length) {
        if (length < 0) {
            throw new IllegalArgumentException("negative length");
        }
        byte[] result = new byte[length];
        for (int index = 0; index < length; index++) {
            long source = Integer.toUnsignedLong(address) + index;
            if (source > 0xFFFF_FFFFL) {
                throw MemoryFault.busError(address, "read crosses the 32-bit space");
            }
            result[index] = (byte) readByte((int) source);
        }
        return result;
    }

    public int frameCount() {
        return ramFrames.size();
    }

    /**
     * Number of distinct RAM frames visible to this memory, shared or private.
     */
    public int residentFrameCount() {
        java.util.HashSet<Integer> indices = new java.util.HashSet<>(sharedFrames.keySet());
        indices.addAll(ramFrames.keySet());
        return indices.size();
    }

    /**
     * Publishes every currently visible frame as an immutable shared snapshot
     * and returns a second view of it.
     *
     * <p>The returned memory and this one share frame arrays. The first write
     * to a frame on either side copies only that frame, so a snapshot never
     * clones the 4 GiB space and two VMs cannot observe each other's stores.</p>
     */
    public PhysicalMemory snapshot() {
        Map<Integer, byte[]> visible = new HashMap<>(sharedFrames);
        visible.putAll(ramFrames);
        sharedFrames = Map.copyOf(visible);
        ramFrames.clear();
        return new PhysicalMemory(programRom, programRomMappedSize,
                bios, biosMappedSize, ramSize, sharedFrames);
    }

    private int readProgramRomByte(int offset) {
        return offset < programRom.length ? programRom[offset] & 0xFF : 0;
    }

    private int readBiosByte(int offset) {
        return offset < bios.length ? bios[offset] & 0xFF : 0;
    }

    private byte[] frameForRead(int address) {
        int index = ramFrameIndex(address);
        byte[] frame = ramFrames.get(index);
        return frame != null ? frame : sharedFrames.get(index);
    }

    private byte[] frameForWrite(int address) {
        int index = ramFrameIndex(address);
        byte[] frame = ramFrames.get(index);
        if (frame != null) {
            return frame;
        }
        byte[] shared = sharedFrames.get(index);
        byte[] created = shared == null ? new byte[PAGE_SIZE] : shared.clone();
        byte[] previous = ramFrames.putIfAbsent(index, created);
        return previous != null ? previous : created;
    }

    private static void checkWordAlignment(int address) {
        if ((address & (Integer.BYTES - 1)) != 0) {
            throw new IllegalArgumentException(
                    "physical word access is not 4-byte aligned: 0x"
                            + Integer.toHexString(address));
        }
    }

    private int ramFrameIndex(int address) {
        long offset = Integer.toUnsignedLong(address) - Integer.toUnsignedLong(RAM_BASE);
        return (int) (offset >>> PAGE_SHIFT);
    }

    private static int roundUpToPage(int value) {
        if (value == 0) {
            return 0;
        }
        return (int) (((value + (long) PAGE_SIZE - 1) / PAGE_SIZE) * PAGE_SIZE);
    }

    @Override
    public String toString() {
        return "PhysicalMemory[programRom=" + programRom.length + "B, bios=" + bios.length
                + "B, ram=" + ramSize + "B, frames=" + residentFrameCount() + "]";
    }

    /**
     * Clears all RAM frames visible to this memory. The ROM is immutable and a
     * snapshot that shares the old frames is not affected.
     */
    public void clearRam() {
        ramFrames.clear();
        sharedFrames = Map.of();
    }

    /**
     * Exposes a copy of a visible RAM frame for diagnostics.
     */
    public byte[] ramFrame(int frameIndex) {
        byte[] frame = ramFrames.get(frameIndex);
        if (frame == null) {
            frame = sharedFrames.get(frameIndex);
        }
        if (frame == null) {
            return null;
        }
        synchronized (frame) {
            return Arrays.copyOf(frame, frame.length);
        }
    }
}
