package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The library's CFIs against those Grimmory's reader makes itself: {@code tools/reader-cfi} runs the reader's own code in
 * Chromium and writes, per spine file, how the browser parsed it and the CFI and first characters of every text in it.
 * The same CFIs must come out here, from the same tree.
 *
 * <p>Captures of the committed books are in {@code moonsync/reader/}. Others, beside their books in the folder
 * {@code MOON_READER_CAPTURES} names, are checked too.
 */
class ReaderCaptureTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /**
     * The reader writes the parsed file out again, as XML, before the browser shows it. That escapes what HTML keeps raw,
     * so an {@code <xmp>} shows {@code &lt;b&gt;}: only the CFIs are compared there. The file also has a
     * {@code <noscript>}, which makes it inexact, but not to the capture tool: that lets no scripts run.
     */
    private static final String RAW_TEXT = "Text/raw-text.xhtml";

    @TestFactory
    Stream<DynamicTest> cfisAreTheReadersOwn() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String name : List.of("edge-cases", "ulysses")) {
            Path book = TestEpubs.resource("moonsync/books/" + name + ".epub");
            add(tests, TestEpubs.resource("moonsync/reader/" + name + ".json"), book);
            tests.add(DynamicTest.dynamicTest(book.getFileName() + " is checked whole", () -> assertThat(EpubPackage.read(book))
                    .satisfies(epub -> assertThat(IntStream.range(0, epub.spineLength()).filter(i -> !epub.spineHref(i).equals(RAW_TEXT)))
                            .allMatch(i -> readerText(epub, i).exact()))));
        }
        String folder = System.getenv("MOON_READER_CAPTURES");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                for (Path capture : files.filter(f -> f.toString().endsWith(".json") && !ReaderCapture.isOfMobi(f)).sorted().toList()) {
                    add(tests, capture, capture.resolveSibling(capture.getFileName().toString().replaceAll("json$", "epub")));
                }
            }
        }
        return tests.stream();
    }

    private static void add(List<DynamicTest> tests, Path capture, Path book) {
        tests.add(DynamicTest.dynamicTest(book.getFileName().toString(), () -> check(JSON.readTree(Files.readString(capture)), book)));
    }

    private static void check(JsonNode capture, Path book) {
        EpubPackage epub = EpubPackage.read(book);
        assertThat(capture).hasSize(epub.spineLength());
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < epub.spineLength(); i++) {
            JsonNode file = capture.get(i);
            String type = file.get("type").asString("none");
            String at = book.getFileName() + " " + epub.spineHref(i) + " (" + type + "): ";
            if (type.equals("image/svg+xml")) {
                continue; // its places are unresolvable
            }
            ReaderText reader;
            try {
                reader = readerText(epub, i);
            } catch (EpubContentException e) {
                if (file.get("count").asInt() > 0) {
                    failures.add(at + "has texts in the reader, but " + e.getMessage());
                }
                continue;
            }
            if (!type.equals(reader.xml() ? "application/xhtml+xml" : "text/html")) {
                failures.add(at + (reader.xml() ? "XML" : "HTML") + " here");
                continue;
            }
            boolean rawText = at.startsWith("edge-cases.epub " + RAW_TEXT);
            if (!reader.exact() && !rawText) {
                continue; // says itself that the reader has other text
            }
            ReaderCapture.difference(file, reader.text(), epub.spineCfi(i), rawText)
                    .ifPresent(difference -> failures.add(at + difference));
        }
        assertThat(failures).isEmpty();
    }

    private static ReaderText readerText(EpubPackage epub, int spineIndex) {
        return ReaderText.of(epub, spineIndex);
    }
}
