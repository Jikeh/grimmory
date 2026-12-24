package org.booklore.service.moonsync.position.mobi;

import org.booklore.service.moonsync.position.epub.ReaderCapture;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The CFIs of MOBI books against those Grimmory's reader makes itself in Chromium: {@code ReaderCaptureTest} for the MOBI
 * family. The harness runs the same reader with jsdom as the browser; this is the browser.
 */
class MobiReaderCaptureTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TestFactory
    Stream<DynamicTest> cfisAreTheReadersOwn() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String book : List.of(TestMobis.JOINT, TestMobis.EDGE_CASES_MOBI6, TestMobis.EDGE_CASES_MOBI6_VALID, TestMobis.EDGE_CASES_KF8)) {
            tests.add(test(TestMobis.resource("reader/" + book + ".json"), TestMobis.path(book)));
        }
        String folder = System.getenv("MOON_READER_CAPTURES");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                files.filter(ReaderCapture::isOfMobi).sorted().forEach(capture ->
                        tests.add(test(capture, capture.resolveSibling(capture.getFileName().toString().replaceAll("\\.json$", "")))));
            }
        }
        return tests.stream();
    }

    private static DynamicTest test(Path capture, Path book) {
        return DynamicTest.dynamicTest(book.getFileName().toString(),
                () -> check(JSON.readTree(Files.readString(capture)), MobiBook.read(book),
                        NOT_EXACT.getOrDefault(book.getFileName().toString(), Set.of())));
    }

    /** The sections whose text isn't compared, because the reader's isn't certain. In a real book none is expected. */
    private static final Map<String, Set<Integer>> NOT_EXACT = Map.of(
            TestMobis.EDGE_CASES_MOBI6, Set.of(4, 5), TestMobis.EDGE_CASES_MOBI6_VALID, Set.of(4, 5),
            TestMobis.EDGE_CASES_KF8, Set.of(2, 3, 6));

    private static void check(JsonNode capture, MobiBook book, Set<Integer> notExact) {
        assertThat(capture).hasSize(book.sections().size());
        List<String> failures = new ArrayList<>();
        // The capture opens the sections in order, and what the reader has met before decides how it takes the next one.
        boolean asHtml = false;
        for (MobiSection section : book.sections()) {
            JsonNode captured = capture.get(section.index());
            String type = captured.get("type").asString("none");
            asHtml |= !section.xml();
            String expected = !section.shown() ? "none" : asHtml ? "text/html" : "application/xhtml+xml";
            String at = "section " + section.index() + " (" + type + "): ";
            if (!type.equals(expected)) {
                failures.add(at + expected + " here");
            } else if (section.shown() && book.isExact(section)) {
                ReaderCapture.difference(captured, section.text(), section.cfi(), false)
                        .ifPresent(difference -> failures.add(at + difference));
            }
        }
        assertThat(failures).isEmpty();
        assertThat(book.sections()).filteredOn(section -> section.shown() && !book.isExact(section))
                .extracting(MobiSection::index).containsExactlyInAnyOrderElementsOf(notExact);
    }
}
