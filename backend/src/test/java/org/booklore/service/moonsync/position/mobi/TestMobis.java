package org.booklore.service.moonsync.position.mobi;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** The committed MOBI books, whole and damaged. {@code tools/moon-harness/edge-cases/make_mobi.py} makes the edge cases. */
final class TestMobis {

    static final String JOINT = "alice-azw.azw";
    static final String EDGE_CASES_MOBI6 = "edge-cases-mobi6.mobi";
    static final String EDGE_CASES_KF8 = "edge-cases-kf8.azw3";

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
}
