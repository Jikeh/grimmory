package org.booklore.service.moonsync.position.mobi;

import org.jspecify.annotations.Nullable;

/**
 * What record 0 of a book, or of the KF8 half of a joint file, says about how to decode the text.
 *
 * @param isProtected   whether the text is encrypted
 * @param compression   {@link #NOT_COMPRESSED}, {@link #PALM_DOC} or {@link #HUFF_CDIC}
 * @param textRecords   how many records of text follow
 * @param encoding      the text's code page
 * @param huffman       the records with the Huffman tables
 * @param trailingFlags what is appended to each text record ({@link MobiTextRecords})
 * @param kf8Record     in a joint file's first half, where the KF8 half starts; else {@code null}
 * @param hasExth       whether there are extended headers
 * @param kf8           what only a KF8 header has, else {@code null}
 */
record MobiHeader(boolean isProtected, int compression, int textRecords, long encoding, Huffman huffman,
                  long trailingFlags, @Nullable Integer kf8Record, boolean hasExth, @Nullable Kf8 kf8) {

    static final int NOT_COMPRESSED = 1;
    static final int PALM_DOC = 2;
    static final int HUFF_CDIC = 17480;

    private static final int KF8_VERSION = 8;
    private static final int EXTH_FLAG = 0x40;
    private static final int EXTH_KF8_RECORD = 121;
    private static final long NONE = 0xFFFFFFFFL;

    record Huffman(long first, long count) {
    }

    /** The records with the boundaries of the text's parts, the pieces, and the skeletons they go in. */
    record Kf8(long flows, long fragments, long skeletons) {
    }

    static boolean isHeader(byte[] record) {
        return MobiBytes.hasMagic(record, 16, "MOBI");
    }

    static MobiHeader of(byte[] record) {
        if (!isHeader(record)) {
            throw new MobiContentException("no MOBI header");
        }
        long version = MobiBytes.uint32(record, 36);
        boolean hasExth = (MobiBytes.uint32(record, 128) & EXTH_FLAG) != 0;
        return new MobiHeader(MobiBytes.uint16(record, 12) != 0,
                MobiBytes.uint16(record, 0), MobiBytes.uint16(record, 8), MobiBytes.uint32(record, 28),
                new Huffman(MobiBytes.uint32(record, 112), MobiBytes.uint32(record, 116)), MobiBytes.uint32(record, 240),
                hasExth ? kf8Record(record, 16 + MobiBytes.size(record, 20)) : null, hasExth,
                version < KF8_VERSION ? null
                        : new Kf8(MobiBytes.uint32(record, 192), MobiBytes.uint32(record, 248), MobiBytes.uint32(record, 252)));
    }

    boolean isKf8() {
        return kf8 != null;
    }

    private static @Nullable Integer kf8Record(byte[] record, int exth) {
        if (!MobiBytes.hasMagic(record, exth, "EXTH")) {
            throw new MobiContentException("no EXTH header");
        }
        Integer found = null;
        int at = exth + 12;
        for (long left = MobiBytes.uint32(record, exth + 8); left > 0; left--) {
            int length = MobiBytes.size(record, at + 4);
            if (length < 8) {
                throw new MobiContentException("damaged EXTH header");
            }
            if (MobiBytes.uint32(record, at) == EXTH_KF8_RECORD) {
                long value = MobiBytes.uint32(record, at + 8);
                found = value == NONE ? null : (int) Math.min(value, Integer.MAX_VALUE);
            }
            at = Math.addExact(at, length);
        }
        return found;
    }
}
