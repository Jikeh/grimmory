package org.booklore.service.moonsync.position.epub;

import org.booklore.model.enums.BookFileType;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Which format a book has, more exactly than its file name says, to count books by it. */
final class BookFormats {

    private static final Pattern VERSION = Pattern.compile("<(?:\\w+:)?package\\b[^>]*\\bversion=[\"'](\\d)");
    /** In the header of a Palm database: how many records it has, and where the first one is. */
    private static final int RECORD_COUNT = 76;
    private static final int FIRST_RECORD = 78;
    /** In that record. */
    private static final int MOBI_VERSION = 36;
    private static final int KF8 = 8;
    private static final String BOUNDARY = "BOUNDARY";

    private BookFormats() {
    }

    static String of(Path book) {
        try {
            return SyncedBooks.typeOf(book) == BookFileType.EPUB ? epub(book) : mobi(Files.readAllBytes(book));
        } catch (IOException | RuntimeException _) {
            return SyncedBooks.typeOf(book) + " that can't be read";
        }
    }

    private static String epub(Path book) throws IOException {
        // Names that aren't UTF-8 don't matter here.
        try (ZipFile zip = new ZipFile(book.toFile(), Charset.forName("IBM437"))) {
            ZipEntry opf = zip.stream().filter(entry -> entry.getName().endsWith(".opf")).findFirst().orElse(null);
            Matcher version = VERSION.matcher(opf == null ? "" : new String(zip.getInputStream(opf).readAllBytes(), UTF_8));
            return version.find() ? "EPUB " + version.group(1) : "EPUB";
        }
    }

    private static String mobi(byte[] book) {
        ByteBuffer bytes = ByteBuffer.wrap(book);
        int version = bytes.getInt(bytes.getInt(FIRST_RECORD) + MOBI_VERSION);
        // The record between the two halves of a joint file.
        boolean joint = IntStream.range(0, bytes.getShort(RECORD_COUNT)).map(i -> bytes.getInt(FIRST_RECORD + 8 * i))
                .anyMatch(at -> new String(book, at, Math.min(BOUNDARY.length(), book.length - at), ISO_8859_1).equals(BOUNDARY));
        return version == KF8 ? "KF8" : joint ? "MOBI6 and KF8" : "MOBI6";
    }
}
