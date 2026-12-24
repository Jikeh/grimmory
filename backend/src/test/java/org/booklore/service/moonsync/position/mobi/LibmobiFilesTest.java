package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.NavPoint;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The port of what libmobi makes of a book against libmobi itself: the output of {@code mobitool -e} (version 0.12). It is
 * committed for one real book and the edge cases, of which {@code tools/moon-harness/edge-cases/make_mobi.py} makes a MOBI6
 * book without compression for libmobi. For others, {@code MOON_LIBMOBI_EPUBS} names a folder with a
 * {@code <book>.epub} for each {@code <book>} in the folder {@code MOON_READER_CAPTURES}.
 */
class LibmobiFilesTest {

    @TestFactory
    Stream<DynamicTest> filesAreLibmobisOwn() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        tests.add(test(TestMobis.path(TestMobis.JOINT), TestMobis.resource("device/alice-azw.libmobi.epub")));
        for (String book : List.of(TestMobis.EDGE_CASES_MOBI6, TestMobis.EDGE_CASES_MOBI6_VALID, TestMobis.EDGE_CASES_KF8)) {
            tests.add(test(TestMobis.path(book), TestMobis.resource("libmobi/" + book + ".epub")));
        }
        String folder = System.getenv("MOON_LIBMOBI_EPUBS");
        if (folder != null && !folder.isBlank()) {
            Path books = Path.of(System.getenv("MOON_READER_CAPTURES"));
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                files.filter(file -> file.toString().endsWith(".epub")).sorted().forEach(epub ->
                        tests.add(test(books.resolve(epub.getFileName().toString().replaceAll("\\.epub$", "")), epub)));
            }
        }
        return tests.stream();
    }

    private static DynamicTest test(Path book, Path libmobi) {
        return DynamicTest.dynamicTest(book.getFileName().toString(), () -> {
            LibmobiFiles files = MobiSource.read(book, LibmobiFiles::of);
            try (ZipFile zip = new ZipFile(libmobi.toFile())) {
                List<String> expected = zip.stream().map(ZipEntry::getName).filter(name -> name.matches("OEBPS/(part|flow).*"))
                        .map(name -> name.substring(6)).toList();
                assertThat(files.names()).filteredOn(name -> name.matches("(part|flow).*")).containsExactlyInAnyOrderElementsOf(expected);
                for (String name : expected) {
                    // Of a stylesheet, the names of the fonts aren't compared: the port doesn't unpack them.
                    String theirs = new String(zip.getInputStream(zip.getEntry("OEBPS/" + name)).readAllBytes(), StandardCharsets.ISO_8859_1);
                    String ours = new String(files.read(name), StandardCharsets.ISO_8859_1);
                    int at = Arrays.mismatch(ours.toCharArray(), (name.endsWith(".css") ? theirs.replace(".otf", ".ttf") : theirs).toCharArray());
                    if (at >= 0) {
                        assertThat(ours.substring(Math.max(0, at - 60), Math.min(ours.length(), at + 60))).as("%s at %d", name, at)
                                .isEqualTo(theirs.substring(Math.max(0, at - 60), Math.min(theirs.length(), at + 60)));
                    }
                }
            }
            assertThat(contents(EpubPackage.ofMobi(files, LibmobiFiles.PACKAGE))).isEqualTo(contents(EpubPackage.read(libmobi)));
        });
    }

    private static List<NavPoint> contents(EpubPackage epub) {
        return epub.navPoints().orElse(List.of());
    }
}
