package org.booklore.service.moonsync.position.mobi;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;

/**
 * The records of a Palm database, the container of every MOBI file. The second half of a joint MOBI6+KF8 file counts its
 * records from its own header ({@link #from}).
 *
 * @param starts where each record starts in the file, and at the end the file's length
 */
record MobiRecords(RandomAccessFile file, long[] starts, int first) {

    private static final int HEADER_LENGTH = 78;
    /** Records of text have a few KB, the others that are read here 64 KB at most. */
    private static final int MAX_RECORD = 16 << 20;

    /** @throws MobiContentException when it isn't a MOBI book */
    static MobiRecords of(RandomAccessFile file) throws IOException {
        byte[] header = read(file, 0, HEADER_LENGTH);
        if (!MobiBytes.hasMagic(header, 60, "BOOKMOBI")) {
            throw new MobiContentException("not a MOBI book");
        }
        int count = MobiBytes.uint16(header, 76);
        byte[] list = read(file, HEADER_LENGTH, HEADER_LENGTH + 8L * count);
        long[] starts = new long[count + 1];
        for (int i = 0; i < count; i++) {
            starts[i] = MobiBytes.uint32(list, 8 * i);
            // No two records share bytes, so that together they are never larger than the file.
            if (i > 0 && starts[i] < starts[i - 1]) {
                throw new MobiContentException("record " + i + " starts before the one before it");
            }
        }
        starts[count] = file.length();
        return new MobiRecords(file, starts, 0);
    }

    MobiRecords from(int record) {
        return new MobiRecords(file, starts, record);
    }

    boolean has(long index) {
        return index >= 0 && first + index < starts.length - 1;
    }

    /** @throws UncheckedIOException when the file can't be read */
    byte[] record(long index) {
        if (!has(index)) {
            throw new MobiContentException("no record " + index);
        }
        long record = first + index;
        try {
            return read(file, starts[(int) record], starts[(int) record + 1]);
        } catch (IOException e) {
            // Not a damaged book: nothing may be concluded from it, such as that a half of the book can't be read.
            throw new UncheckedIOException(e);
        }
    }

    /** Where a record that there is starts in the file. */
    long start(long index) {
        return starts[(int) (first + index)];
    }

    int length(long index) {
        return Math.toIntExact(starts[(int) (first + index) + 1] - start(index));
    }

    /** The first {@code length} bytes of a record that there is, or all of a shorter one. */
    byte[] start(long index, int length) {
        try {
            return read(file, start(index), start(index) + Math.min(length, length(index)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What the file has of {@code [from, to)}. */
    private static byte[] read(RandomAccessFile file, long from, long to) throws IOException {
        long end = Math.min(to, file.length());
        if (end - from > MAX_RECORD) {
            throw new MobiContentException("a record of " + (end - from) + " bytes");
        }
        byte[] bytes = new byte[(int) Math.max(0, end - from)];
        if (bytes.length > 0) {
            file.seek(from);
            file.readFully(bytes);
        }
        return bytes;
    }
}
