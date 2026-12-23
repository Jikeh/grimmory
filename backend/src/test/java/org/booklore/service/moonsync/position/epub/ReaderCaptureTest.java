package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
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
     * so an {@code <xmp>} shows {@code &lt;b&gt;}: only the CFIs are compared there.
     */
    private static final String WITH_ESCAPED_RAW_TEXT = "edge-cases.epub Text/raw-text.xhtml";

    @TestFactory
    Stream<DynamicTest> cfisAreTheReadersOwn() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String name : List.of("edge-cases", "ulysses")) {
            Path book = TestEpubs.resource("moonsync/books/" + name + ".epub");
            add(tests, TestEpubs.resource("moonsync/reader/" + name + ".json"), book);
            tests.add(DynamicTest.dynamicTest(book.getFileName() + " is checked whole", () -> assertThat(EpubPackage.read(book))
                    .satisfies(epub -> assertThat(IntStream.range(0, epub.spineLength())).allMatch(i -> readerText(epub, i).exact()))));
        }
        String folder = System.getenv("MOON_READER_CAPTURES");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.list(Path.of(folder))) {
                for (Path capture : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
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
            if (!reader.exact()) {
                continue; // says itself that the reader has other text
            }
            List<String[]> texts = texts(reader.text(), epub.spineCfi(i));
            boolean escaped = at.startsWith(WITH_ESCAPED_RAW_TEXT);
            for (JsonNode sample : file.get("texts")) {
                int number = sample.get(0).asInt();
                String[] here = number < texts.size() ? texts.get(number) : new String[] {"nothing", ""};
                if (!here[0].equals(sample.get(1).asString()) || !escaped && !here[1].equals(sample.get(2).asString())) {
                    failures.add(at + "text " + number + " is " + sample + " in the reader, " + String.join(" ", here) + " here");
                    break;
                }
            }
            if (texts.size() != file.get("count").asInt()) {
                failures.add(at + texts.size() + " texts, " + file.get("count").asInt() + " in the reader");
            } else if (!escaped && !digest(texts).equals(file.get("sha256").asString())) {
                failures.add(at + "another digest than in the reader");
            }
        }
        assertThat(failures).isEmpty();
    }

    private static ReaderText readerText(EpubPackage epub, int spineIndex) {
        return ReaderText.of(epub.spineContent(spineIndex), epub.spineMediaType(spineIndex).orElse(null));
    }

    /** The capture's {@code texts}: every text with anything to see, as the CFI of its first such character and what follows. */
    private static List<String[]> texts(ChapterText text, String spineCfi) {
        ChapterCfi cfi = new ChapterCfi(text);
        List<String[]> texts = new ArrayList<>();
        for (ChapterText.Segment segment : text.segments()) {
            String content = segment.node().getWholeText();
            int shown = 0;
            while (shown < content.length() && isSpace(content.charAt(shown))) {
                shown++;
            }
            if (shown < content.length()) {
                texts.add(new String[] {EpubCfi.write(spineCfi, cfi.point(segment.start() + shown).orElseThrow()),
                        content.substring(shown, Math.min(content.length(), shown + 40))});
            }
        }
        return texts;
    }

    private static boolean isSpace(char c) {
        return String.valueOf(c).matches("[\\s\\p{Z}\uFEFF]");
    }

    private static String digest(List<String[]> texts) {
        StringBuilder all = new StringBuilder();
        texts.forEach(text -> all.append(text[0]).append('\t').append(text[1]).append('\n'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(all.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
