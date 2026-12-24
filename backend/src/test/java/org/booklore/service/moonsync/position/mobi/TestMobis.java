package org.booklore.service.moonsync.position.mobi;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

/** The committed MOBI books, whole and damaged. {@code tools/moon-harness/edge-cases/make_mobi.py} makes the edge cases. */
final class TestMobis {

    static final String JOINT = "alice-azw.azw";
    static final String EDGE_CASES_MOBI6 = "edge-cases-mobi6.mobi";
    /** The same book without what makes positions in it impossible. */
    static final String EDGE_CASES_MOBI6_VALID = "edge-cases-mobi6-valid.mobi";
    static final String EDGE_CASES_KF8 = "edge-cases-kf8.azw3";

    private static final int NONE = -1;

    private TestMobis() {
    }

    static Path path(String book) {
        return resource("books/" + book);
    }

    static Path resource(String name) {
        try {
            return Path.of(Objects.requireNonNull(TestMobis.class.getClassLoader().getResource("moonsync/" + name), name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] bytes(String book) {
        try {
            return Files.readAllBytes(path(book));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path write(Path folder, byte[] book) {
        try {
            return Files.write(folder.resolve("book.mobi"), book);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Where a record starts in the file. */
    static int start(byte[] book, int record) {
        return ByteBuffer.wrap(book).getInt(78 + 8 * record);
    }

    /** A file with these records, {@code records[0]} being the header. */
    static byte[] ofRecords(byte[]... records) {
        int start = 78 + 8 * records.length;
        ByteBuffer book = ByteBuffer.allocate(start + Arrays.stream(records).mapToInt(record -> record.length).sum());
        book.position(60).put("BOOKMOBI".getBytes(StandardCharsets.US_ASCII)).position(76).putShort((short) records.length);
        for (byte[] record : records) {
            book.putInt(start).putInt(0);
            start += record.length;
        }
        for (byte[] record : records) {
            book.put(record);
        }
        return book.array();
    }

    /** The header of a MOBI6 book in UTF-8 whose text records are followed by its Huffman tables, if it has any. */
    static byte[] header(int compression, int textRecords, int huffmanRecords) {
        return ByteBuffer.allocate(248).putShort(0, (short) compression).putShort(8, (short) textRecords)
                .put(16, "MOBI".getBytes(StandardCharsets.US_ASCII)).putInt(20, 232).putInt(28, 65001).putInt(36, 6)
                .putInt(40, NONE).putInt(108, NONE).putInt(244, NONE) // words of a dictionary, resources, contents
                .putInt(112, 1 + textRecords).putInt(116, huffmanRecords).array();
    }

    /** A MOBI6 book of one record, which isn't compressed. */
    static byte[] ofText(String text) {
        return ofRecords(header(1, 1, 0), text.getBytes(StandardCharsets.UTF_8));
    }
}
