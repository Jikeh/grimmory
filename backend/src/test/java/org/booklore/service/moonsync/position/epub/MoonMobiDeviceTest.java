package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.mobi.MobiBook;
import org.booklore.service.moonsync.position.mobi.MobiSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * MOBI positions captured on the phone. Moon+ reads a MOBI-family book as the HTML files and the NCX that the library
 * libmobi makes of it, and everything after that is what it does with an EPUB. So here such books are made into EPUBs, in
 * which the captures must be exactly where the code for EPUBs says: by libmobi itself ({@code alice-azw.libmobi.epub}),
 * and with the sections {@link MobiBook} decodes.
 *
 * <p>Not checked is {@code po-chapter0-start}: it is open whether Moon+ adds the cover to chapter 0
 * ({@code docs/moon-sync/mobi-decoding.md}).
 *
 * <p>The captures say nothing about which half of the joint file Moon+ reads: for this book, both give the same text.
 */
class MoonMobiDeviceTest {

    private static final String AZW_BY_LIBMOBI = "moonsync/device/alice-azw.libmobi.epub";

    @TempDir
    private Path dir;

    private static MoonRendered chunk(EpubPackage epub, JsonNode parsed) {
        return MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(parsed.get("chapter").asInt()).orElseThrow(), epub,
                MoonRenderMode.DEFAULT).rendered(parsed.get("split").asInt());
    }

    private static JsonNode po(String fixture, String id) {
        return TestEpubs.deviceFixture(fixture).get("captures").valueStream()
                .filter(capture -> capture.get("id").asString().equals(id)).findFirst().orElseThrow().get("parsed");
    }

    private static void assertProbes(EpubPackage epub, String fixture, int count) {
        List<JsonNode> probes = TestEpubs.deviceFixture(fixture).get("captures").valueStream()
                .filter(capture -> capture.get("kind").asString().equals("probe")).toList();
        assertThat(probes).hasSize(count);
        for (JsonNode probe : probes) {
            JsonNode parsed = probe.get("parsed");
            assertThat(chunk(epub, parsed).text().substring(parsed.get("position").asInt())).as(probe.get("id").asString())
                    .startsWith(probe.get("text").asString());
        }
    }

    /** What the last page's first words were wasn't written down. */
    private static void assertEndsWithTheBook(EpubPackage epub, String fixture) {
        JsonNode end = po(fixture, "po-end-of-book");
        assertThat(chunk(epub, end).exactLength()).isGreaterThan(end.get("offset").asInt());
        assertThat(MoonChapterAssembly.of(epub).chapter(end.get("chapter").asInt() + 1)).isEmpty();
    }

    private static void assertAliceAzw(EpubPackage epub) {
        assertProbes(epub, "alice-azw", 3);
        assertThat(chunk(epub, po("alice-azw", "po-chapter-i-start")).text()).startsWith("I\u2014DOWN THE RABBIT-HOLE");
        assertEndsWithTheBook(epub, "alice-azw");
    }

    @Test
    void capturesInAKf8BookAreWhereLibmobiHasThem() {
        assertAliceAzw(EpubPackage.read(TestEpubs.resource(AZW_BY_LIBMOBI)));
    }

    /** libmobi's file number i is the decoder's section number i. */
    @Test
    void capturesInAKf8BookAreWhereTheDecodedSectionsHaveThem() throws IOException {
        List<MobiSection> sections = MobiBook.read(TestEpubs.resource("moonsync/books/alice-azw.azw")).sections();
        assertThat(sections).hasSize(2);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile libmobi = new ZipFile(TestEpubs.resource(AZW_BY_LIBMOBI).toFile())) {
            for (var entry : libmobi.stream().toList()) {
                entries.put(entry.getName(), libmobi.getInputStream(entry).readAllBytes());
            }
        }
        for (MobiSection section : sections) {
            assertThat(entries.replace("OEBPS/part%05d.html".formatted(section.index()), section.html().getBytes(StandardCharsets.UTF_8)))
                    .isNotNull();
        }
        assertAliceAzw(EpubPackage.read(TestEpubs.zipBytes(dir, "decoded.epub", entries)));
    }

    /**
     * Each chapter of this book is a section, which starts with the chapter's number. The first one is chapter 1. MOBI6 has
     * the number of a picture's record where libmobi writes an address: Moon+ only counts a picture that has one.
     */
    @Test
    void capturesInAMobi6BookAreWhereTheDecodedSectionsHaveThem() {
        JsonNode fixture = TestEpubs.deviceFixture("alice-mobi");
        Path book = TestEpubs.deviceBook(fixture).orElse(null);
        assumeThat(book).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)",
                fixture.at("/book/moonFileName").asString()).isNotNull();
        List<MobiSection> sections = MobiBook.read(book).sections();
        int first = IntStream.range(0, sections.size())
                .filter(i -> TestEpubs.plainText(sections.get(i).html()).strip().startsWith("1. Down The Rabbit-Hole")).findFirst().orElseThrow();
        Map<String, String> files = new LinkedHashMap<>();
        sections.forEach(section -> files.put("s" + section.index() + ".html", section.html().replace(" recindex=", " src=")));
        String navPoints = IntStream.range(0, 12)
                .mapToObj(i -> TestEpubs.navPoint(String.valueOf(i + 1), "Chapter " + (i + 1), "s" + (first + i) + ".html"))
                .collect(Collectors.joining());
        EpubPackage epub = EpubPackage.read(TestEpubs.epub(dir, TestEpubs.opf(true, files.keySet().toArray(String[]::new)),
                TestEpubs.ncx(navPoints), files));

        assertProbes(epub, "alice-mobi", 5);
        assertThat(chunk(epub, po("alice-mobi", "po-chapter1-start")).text()).startsWith("1. Down The Rabbit-Hole");
        JsonNode page = po("alice-mobi", "po-chapter1-p3");
        assertThat(chunk(epub, page).text().substring(page.get("offset").asInt())).startsWith("I think\u2014\u2019 (she was rather glad");
        assertEndsWithTheBook(epub, "alice-mobi");
    }
}
