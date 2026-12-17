package me.majhrs16.suite.iflow.vm.memory.v3;

/**
 * Physical reservation held by one core for an aligned 32-bit or 64-bit range.
 */
record Reservation(int base, int bytes) {

    boolean overlaps(int position) {
        long start = Integer.toUnsignedLong(base);
        return Integer.toUnsignedLong(position) >= start
                && Integer.toUnsignedLong(position) < start + bytes;
    }
}
