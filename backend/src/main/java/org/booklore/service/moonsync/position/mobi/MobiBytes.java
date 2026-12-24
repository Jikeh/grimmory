package org.booklore.service.moonsync.position.mobi;

import java.util.Arrays;

/** Reading the big-endian numbers and the slices of a MOBI record, with a truncated record as a {@link MobiContentException}. */
final class MobiBytes {

    private MobiBytes() {
    }

    static int uint8(byte[] bytes, int at) {
        return (int) uint(bytes, at, 1);
    }

    static int uint16(byte[] bytes, int at) {
        return (int) uint(bytes, at, 2);
    }

    static long uint32(byte[] bytes, int at) {
        return uint(bytes, at, 4);
    }

    /** A {@link #uint32} that is a length, a count or a place in a record: more than an {@code int} holds is damage. */
    static int size(byte[] bytes, int at) {
        long value = uint32(bytes, at);
        if (value > Integer.MAX_VALUE) {
            throw new MobiContentException("number out of range at " + at + ": " + value);
        }
        return (int) value;
    }

    private static long uint(byte[] bytes, int at, int length) {
        if (at < 0 || at > bytes.length - length) {
            throw new MobiContentException("truncated record: " + length + " bytes at " + at + " of " + bytes.length);
        }
        long value = 0;
        for (int i = at; i < at + length; i++) {
            value = value << 8 | bytes[i] & 0xFF;
        }
        return value;
    }

    static boolean hasMagic(byte[] bytes, int at, String magic) {
        if (at < 0 || at > bytes.length - magic.length()) {
            return false;
        }
        for (int i = 0; i < magic.length(); i++) {
            if ((bytes[at + i] & 0xFF) != magic.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** {@code bytes[from, to)}, of which only what there is, as JavaScript's {@code slice} gives it. */
    static byte[] slice(byte[] bytes, int from, int to) {
        int start = Math.clamp(from, 0, bytes.length);
        return Arrays.copyOfRange(bytes, start, Math.clamp(to, start, bytes.length));
    }
}
