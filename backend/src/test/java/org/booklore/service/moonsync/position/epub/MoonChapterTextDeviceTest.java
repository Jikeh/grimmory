package org.booklore.service.moonsync.position.epub;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Moon+'s rendered text against the device fixtures (Moon+ 10.8 on a real phone, ticket 00b): every probe's
 * highlighted text sits at exactly its captured (chapter, split, position, length), and every {@code .po} page start
 * whose first words were noted is where the page began (the others only have to lie in their chunk). Books that aren't
 * committed run when {@code MOON_LOCAL_BOOKS} holds them and are reported as skipped otherwise.
 */
class MoonChapterTextDeviceTest {

    /** At line spacing 12 Moon+ recorded the page's second line (pride {@code po-inv1-ch2-p2}). */
    private static final int ONE_LINE = 60;

    /**
     * Captures after a table Moon+ pads with no-break spaces to its font's text widths (Ulysses XV is one two-column
     * table; Pinocchio's chapter 40 ends after the glossary's): Moon+'s offsets there can't be reproduced, and the
     * rendered text must say so ({@link MoonRendered#exactLength()}).
     */
    private static final Map<String, Set<String>> PAST_A_PADDED_TABLE = Map.of(
            "pride-and-prejudice", Set.of(),
            "ulysses", Set.of("U6", "U7", "po-xv-chunk2-last-page"),
            "pinocchio", Set.of("po-end-of-book"));

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio"})
    void everyProbeIsAtExactlyItsCapturedOffset(String fixtureName) {
        Device device = Device.open(fixtureName);
        List<String> failures = new ArrayList<>();
        Set<String> inexact = new TreeSet<>();
        int probes = 0;
        for (JsonNode capture : device.fixture.get("captures")) {
            if (!capture.get("kind").asString().equals("probe")) {
                continue;
            }
            probes++;
            String id = capture.get("id").asString();
            JsonNode parsed = capture.get("parsed");
            int position = parsed.get("position").asInt();
            int length = parsed.get("length").asInt();
            String expected = capture.get("text").asString().replace("<BR>", "\n");
            MoonRendered text = device.chunk(parsed.get("chapter").asInt(), parsed.get("split").asInt());
            if (position + length > text.exactLength()) {
                inexact.add(id);
                continue;
            }
            String actual = slice(text.text(), position, position + length);
            if (!actual.equals(expected)) {
                failures.add(id + ": expected '" + expected + "' at " + position + ", found '" + actual + "'; '"
                        + expected + "' is at " + text.text().indexOf(expected)
                        + " (context: '" + slice(text.text(), position - 30, position + length + 10) + "')");
            }
        }
        assertThat(failures).as("%d probes", probes).isEmpty();
        assertThat(probes).isPositive();
        assertThat(inexact).isSubsetOf(PAST_A_PADDED_TABLE.get(fixtureName));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio"})
    void everyProbeMapsToItsTextInItsSpineFileAndBack(String fixtureName) {
        Device device = Device.open(fixtureName);
        List<String> failures = new ArrayList<>();
        for (JsonNode capture : device.fixture.get("captures")) {
            if (!capture.get("kind").asString().equals("probe")) {
                continue;
            }
            String id = capture.get("id").asString();
            JsonNode parsed = capture.get("parsed");
            int chapter = parsed.get("chapter").asInt();
            int split = parsed.get("split").asInt();
            int position = parsed.get("position").asInt();
            MoonChapterText text = device.chapter(chapter);
            if (position > text.rendered(split).exactLength()) {
                continue; // past a padded table
            }
            MoonChapterText.SpinePosition spine = text.toSpine(split, position).orElse(null);
            if (spine == null) {
                failures.add(id + ": no spine position");
                continue;
            }
            String expected = screenText(capture.get("text").asString().replace("<BR>", " "));
            String found = device.plainText(spine.spineIndex()).substring(spine.offset());
            if (!collapsed(found).startsWith(collapsed(expected))) {
                failures.add(id + ": spine " + spine + " holds '" + found.substring(0, Math.min(40, found.length())) + "'");
            }
            if (!spine.exact()) {
                failures.add(id + ": not exact");
            }
            var back = text.toMoon(spine.spineIndex(), spine.offset()).orElse(null);
            if (back == null || back.split() != split || back.offset() != position) {
                failures.add(id + ": back to " + back + ", not " + split + "@" + position);
            }
        }
        assertThat(failures).isEmpty();
    }

    /** The offsets of the spec's "Device findings", found on the same phone before the fixtures were captured. */
    @Test
    void theSpecsDeviceOffsetsHold() {
        Device device = Device.open("pride-and-prejudice");
        assertStartsAt(device.chunk(1, 0), 1919, "any of them, Mr. Bingle");
        assertStartsAt(device.chunk(1, 0), 1762, "\"I see no occasion for that");
        assertStartsAt(device.chunk(2, 0), 396, "I hope Mr. Bingley will like it, Lizzy.");
        assertStartsAt(device.chunk(2, 0), 1346, "To-morrow fortnight.");
    }

    private static void assertStartsAt(MoonRendered text, int offset, String expected) {
        String found = slice(text.text(), offset, offset + expected.length());
        assertThat(screenText(found).replace('\u2019', '\'')).isEqualTo(expected);
        assertThat(text.exactLength()).isGreaterThanOrEqualTo(offset + expected.length());
    }

    private static String collapsed(String text) {
        return screenText(text).replace('\u00A0', ' ').replaceAll("\\s+", " ").strip();
    }

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio"})
    void onlyCapturesPastAPaddedTableAreInexact(String fixtureName) {
        Device device = Device.open(fixtureName);
        Set<String> inexact = new TreeSet<>();
        for (JsonNode capture : device.fixture.get("captures")) {
            String kind = capture.get("kind").asString();
            if (!kind.equals("probe") && !kind.equals("po")) {
                continue;
            }
            JsonNode parsed = capture.get("parsed");
            int end = kind.equals("po") ? parsed.get("offset").asInt()
                    : parsed.get("position").asInt() + parsed.get("length").asInt();
            MoonRendered text = device.chunk(parsed.get("chapter").asInt(), parsed.get("split").asInt());
            if (end > text.exactLength()) {
                assertThat(text.inexactReason()).as(capture.get("id").asString()).isPresent();
                assertThat(text.inexactReason().orElseThrow()).contains("table");
                inexact.add(capture.get("id").asString());
            }
        }
        assertThat(inexact).isEqualTo(PAST_A_PADDED_TABLE.get(fixtureName));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "rendering-rules"}) // none was noted for pinocchio
    void everyPageStartIsWhereThePageBegan(String fixtureName) {
        Device device = Device.open(fixtureName);
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (JsonNode capture : device.fixture.get("captures")) {
            JsonNode starts = capture.at("/context/pageStartsWith");
            if (!capture.get("kind").asString().equals("po") || starts.isMissingNode()) {
                continue;
            }
            String id = capture.get("id").asString();
            JsonNode parsed = capture.get("parsed");
            int offset = parsed.get("offset").asInt();
            MoonRendered text = device.chunk(parsed.get("chapter").asInt(), parsed.get("split").asInt());
            if (offset > text.exactLength()) {
                continue; // past a padded table: onlyCapturesPastAPaddedTableAreInexact
            }
            checked++;
            String page = screenText(starts.asString());
            boolean lineLate = id.equals("po-inv1-ch2-p2");
            int found = -1;
            for (int at = lineLate ? Math.max(0, offset - ONE_LINE) : offset; at <= offset && found < 0; at++) {
                if (screenText(slice(text.text(), at, at + page.length() * 2)).startsWith(page)) {
                    found = at;
                }
            }
            if (found < 0) {
                failures.add(id + ": page '" + page + "' isn't at .po " + offset + " ('"
                        + slice(text.text(), offset, offset + page.length()) + "')");
            }
        }
        assertThat(checked).isPositive();
        assertThat(failures).isEmpty();
    }

    /**
     * The phone gave a wide picture with {@code width="2em"} or {@code height="12pt"} a line of its own. One of each was looked
     * at, which is no rule, so what comes after such a picture stays inexact here.
     */
    @ParameterizedTest
    @CsvSource({"po-width-em-p2, w3996", "po-height-pt-p2, w5187"})
    void aPictureSizedByTheTextHadItsOwnLine(String id, String firstWord) {
        Device device = Device.open("rendering-rules");
        JsonNode parsed = device.fixture.get("captures").valueStream().filter(capture -> capture.get("id").asString().equals(id))
                .findFirst().orElseThrow().get("parsed");
        MoonRendered text = device.chunk(parsed.get("chapter").asInt(), 0);
        String withOwnLines = text.text().replaceAll("\n?\uFFFC\n?", "\n\uFFFC\n");

        assertThat(text.inexactReason()).isPresent();
        assertThat(withOwnLines.indexOf(firstWord)).isEqualTo(parsed.get("offset").asInt());
    }

    /**
     * A page start as written down from the screen: without the hyphen of a word the screen broke, invisible
     * characters, and with every dash as {@code -}.
     */
    private static String screenText(String text) {
        String visible = text.replaceAll("[\uFEFF\u200A\u200B\u00AD]", "").replaceAll("[\u2014\u2015\u2013]", "-");
        return visible.endsWith("-") ? visible.substring(0, Math.max(0, visible.lastIndexOf(' '))) : visible;
    }

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio"})
    void everyPositionIsInsideItsChunk(String fixtureName) {
        Device device = Device.open(fixtureName);
        List<String> failures = new ArrayList<>();
        for (JsonNode capture : device.fixture.get("captures")) {
            if (!capture.get("kind").asString().equals("po")) {
                continue;
            }
            JsonNode parsed = capture.get("parsed");
            MoonChapterText chapter = device.chapter(parsed.get("chapter").asInt());
            int split = parsed.get("split").asInt();
            if (split >= chapter.chunkCount()) {
                failures.add(capture.get("id").asString() + ": chapter has " + chapter.chunkCount() + " chunks");
                continue;
            }
            int offset = parsed.get("offset").asInt();
            MoonRendered text = chapter.rendered(split);
            if (offset >= text.text().length() && text.inexactReason().isEmpty()) {
                failures.add(capture.get("id").asString() + ": offset " + offset + " past the chunk's "
                        + text.text().length() + " characters, all of them exact");
            }
        }
        assertThat(failures).isEmpty();
    }

    private static String slice(String text, int from, int to) {
        return text.substring(Math.clamp(from, 0, text.length()), Math.clamp(to, 0, text.length()));
    }

    private static final class Device {

        private final JsonNode fixture;
        private final EpubPackage epub;
        private final MoonChapterAssembly assembly;
        private final Map<Integer, MoonChapterText> chapters = new HashMap<>();

        private Device(JsonNode fixture, EpubPackage epub) {
            this.fixture = fixture;
            this.epub = epub;
            this.assembly = MoonChapterAssembly.of(epub);
        }

        static Device open(String name) {
            JsonNode fixture = TestEpubs.deviceFixture(name);
            Path book = TestEpubs.deviceBook(fixture).orElse(null);
            assumeThat(book).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)",
                    fixture.at("/book/moonFileName").asString()).isNotNull();
            return new Device(fixture, EpubPackage.read(book));
        }

        MoonChapterText chapter(int number) {
            return chapters.computeIfAbsent(number, n -> MoonChapterText.of(assembly.chapter(n).orElseThrow(), epub,
                    MoonRenderMode.DEFAULT));
        }

        MoonRendered chunk(int chapter, int split) {
            return chapter(chapter).rendered(split);
        }

        String plainText(int spineIndex) {
            return TestEpubs.plainText(epub.spineContent(spineIndex));
        }
    }
}
