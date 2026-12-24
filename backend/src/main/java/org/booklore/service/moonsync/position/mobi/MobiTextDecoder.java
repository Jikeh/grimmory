package org.booklore.service.moonsync.position.mobi;

import java.nio.charset.Charset;

/**
 * Bytes to text as a browser's {@code TextDecoder} does it. Java's decoders differ in what they make of bytes that aren't
 * valid: three replacement characters or one for an encoded surrogate, a control or a replacement character for the five
 * bytes Windows-1252 leaves open. Each character counts in an offset.
 */
enum MobiTextDecoder {

    UTF_8 {
        @Override
        String decode(byte[] bytes) {
            StringBuilder text = new StringBuilder(bytes.length);
            int at = MobiBytes.hasMagic(bytes, 0, "\u00EF\u00BB\u00BF") ? 3 : 0;
            while (at < bytes.length) {
                int lead = bytes[at++] & 0xFF;
                if (lead < 0x80) {
                    text.append((char) lead);
                    continue;
                }
                int more = lead >= 0xC2 && lead <= 0xDF ? 1 : lead >= 0xE0 && lead <= 0xEF ? 2 : lead >= 0xF0 && lead <= 0xF4 ? 3 : 0;
                // The second byte's range keeps out overlong forms, surrogates and what is past the last character.
                int from = lead == 0xE0 ? 0xA0 : lead == 0xF0 ? 0x90 : 0x80;
                int to = lead == 0xED ? 0x9F : lead == 0xF4 ? 0x8F : 0xBF;
                int character = lead & (0x3F >> more);
                int left = more;
                while (left > 0 && at < bytes.length && (bytes[at] & 0xFF) >= from && (bytes[at] & 0xFF) <= to) {
                    character = character << 6 | bytes[at++] & 0x3F;
                    from = 0x80;
                    to = 0xBF;
                    left--;
                }
                text.appendCodePoint(more == 0 || left > 0 ? REPLACEMENT : character);
            }
            return text.toString();
        }

        @Override
        int length(char character) {
            // Two for each half of a surrogate pair, which is one character of four bytes.
            return character < 0x80 ? 1 : character < 0x800 || Character.isSurrogate(character) ? 2 : 3;
        }

        @Override
        EditedBytes decoded(EditedBytes bytes) {
            return bytes.withoutByteOrderMark();
        }
    },

    WINDOWS_1252 {
        @Override
        String decode(byte[] bytes) {
            char[] text = new String(bytes, Charset.forName("windows-1252")).toCharArray();
            for (int i = 0; i < text.length; i++) {
                if (text[i] == REPLACEMENT) {
                    text[i] = (char) (bytes[i] & 0xFF);
                }
            }
            return new String(text);
        }

        @Override
        int length(char character) {
            return 1;
        }

        @Override
        EditedBytes decoded(EditedBytes bytes) {
            return bytes;
        }
    };

    private static final char REPLACEMENT = '\uFFFD';

    /** Grimmory's reader knows these two code pages and takes every other for UTF-8. */
    static MobiTextDecoder of(long codePage) {
        return codePage == 1252 ? WINDOWS_1252 : UTF_8;
    }

    abstract String decode(byte[] bytes);

    /** How many bytes a character of a decoded text was, if they were valid. */
    abstract int length(char character);

    /** Those of the bytes that {@link #decode} makes characters of. */
    abstract EditedBytes decoded(EditedBytes bytes);
}
