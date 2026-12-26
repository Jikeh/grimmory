package org.booklore.service.moonsync.position.mobi;

import java.nio.ByteBuffer;

/**
 * Alice AZW without the header that says where its KF8 half is, so that everyone reads the MOBI6 half: a real MOBI6 book that
 * can be committed. Both halves have the same text in the same chapters ({@code docs/moon-sync/mobi-decoding.md}).
 */
public final class Mobi6Half {

    private static final int EXTH_KF8_RECORD = 121;
    private static final int NONE = -1;

    private Mobi6Half() {
    }

    public static byte[] bytes() {
        byte[] book = TestMobis.bytes(TestMobis.JOINT);
        ByteBuffer header = ByteBuffer.wrap(book);
        int first = TestMobis.start(book, 0);
        int exth = first + 16 + header.getInt(first + 20);
        int at = exth + 12;
        for (int left = header.getInt(exth + 8); left > 0; left--) {
            if (header.getInt(at) == EXTH_KF8_RECORD) {
                header.putInt(at + 8, NONE);
                return book;
            }
            at += header.getInt(at + 4);
        }
        throw new IllegalStateException("The book has no KF8 half");
    }
}
