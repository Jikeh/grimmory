package org.booklore.service.moonsync.position.mobi;

import java.util.Arrays;

/** PalmDOC compression (LZ77 on one record), with foliate's reading of data that isn't valid. */
final class PalmDoc {

    private PalmDoc() {
    }

    static byte[] decompress(byte[] record) {
        byte[] text = new byte[Math.max(4096, record.length * 2)];
        int length = 0;
        for (int i = 0; i < record.length; i++) {
            if (text.length < length + 10) {
                text = Arrays.copyOf(text, text.length * 2);
            }
            int code = record[i] & 0xFF;
            if (code == 0 || code > 8 && code < 0x80) {
                text[length++] = (byte) code;
            } else if (code <= 8) {
                for (int left = code; left > 0 && i + 1 < record.length; left--) {
                    text[length++] = record[++i];
                }
            } else if (code < 0xC0) {
                int pair = code << 8 | (++i < record.length ? record[i] & 0xFF : 0);
                int distance = (pair & 0x3FFF) >> 3;
                for (int left = (pair & 7) + 3; left > 0; left--) {
                    // A distance to before the start, or none, copies zeros.
                    text[length] = distance > length ? 0 : text[length - distance];
                    length++;
                }
            } else {
                text[length++] = ' ';
                text[length++] = (byte) (code ^ 0x80);
            }
        }
        return Arrays.copyOf(text, length);
    }
}
