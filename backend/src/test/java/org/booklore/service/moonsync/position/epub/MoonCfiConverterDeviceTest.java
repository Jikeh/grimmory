package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.position.mobi.SyncedMobi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Every position captured on a real phone (ticket 00b's fixtures) as a CFI of Grimmory's reader: it leads to the text
 * Moon+ showed there, in the tree the reader has ({@link ReaderCaptureTest} checks that tree against the reader), and
 * back to the same Moon+ position, except for the few in {@link #ONLY_NEAR}. Books that aren't committed run when
 * {@code MOON_LOCAL_BOOKS} holds them.
 *
 * <p>No text was captured for a {@code .po}: there it is the text this library has for Moon+. That this is Moon+'s own is
 * checked by the probes, and by the tests of Moon+'s text for the places that a capture describes.
 */
class MoonCfiConverterDeviceTest {

    private record Position(String id, int chapter, int split, int offset, String text) {
    }

    /**
     * Past a table that Moon+ pads to the width of its font's text, which isn't known: the CFI leads near the place, says
     * so, and comes back here instead.
     */
    private static final Map<String, MoonPoint> ONLY_NEAR = Map.of(
            "ulysses po-xv-chunk2-last-page", new MoonPoint(18, 3, 0, true),
            "ulysses U6", new MoonPoint(18, 3, 0, true),
            "ulysses U7", new MoonPoint(18, 3, 0, true),
            "pinocchio po-end-of-book", new MoonPoint(40, 2, 64704, false));
    /** Moon+'s last chapter has the text of others once more. The way back goes to the first one that has it. */
    private static final String SHOWN_TWICE = "pinocchio Pi7";

    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio", "alice-azw", "alice-mobi"})
    void everyCapturedPositionConvertsToItsTextAndBack(String fixtureName) {
        Device device = Device.open(fixtureName);
        List<String> failures = new ArrayList<>();
        List<Position> positions = positions(device.fixture);
        for (Position position : positions) {
            MoonPoint near = ONLY_NEAR.get(fixtureName + " " + position.id());
            if (near != null) {
                assertThat(device.isExact(position)).as(position.id()).isFalse();
                assertThat(device.thereAndBack(position)).as(position.id()).isEqualTo(near);
                continue;
            }
            String problem = device.problemWith(position);
            if (problem != null) {
                failures.add(position.id() + ": " + problem);
            }
        }
        assertThat(failures).as("%d positions", positions.size()).isEmpty();
        assertThat(positions).isNotEmpty();
    }

    /**
     * Each highlight that a phone made is found where it is, and the CFI covers its text: what {@code MoonHighlightService} gives
     * Grimmory. From there it goes back to where the phone has it, unless that is {@link #SHOWN_TWICE}. Those in {@link #ONLY_NEAR} are found by their text alone.
     */
    @ParameterizedTest
    @ValueSource(strings = {"pride-and-prejudice", "ulysses", "pinocchio", "alice-azw", "alice-mobi"})
    void everyCapturedHighlightBecomesASelectionOfItsText(String fixtureName) {
        Device device = Device.open(fixtureName);
        MoonHighlightFinder finder = new MoonHighlightFinder(device.converter);
        List<String> failures = new ArrayList<>();
        int found = 0;
        for (JsonNode capture : device.fixture.get("captures")) {
            if (!capture.get("kind").asString().equals("probe")) {
                continue;
            }
            MoonAnnotationRecord highlight = MoonAnnotationFile.parseText("1000\nindent:true\ntrim:true\n" + capture.get("raw").asString()).records().getFirst();
            MoonHighlightFinder.Found place = finder.find(highlight);
            if (place.place() == null || !HighlightText.key(device.converter.textOf(place.place())).equals(HighlightText.key(highlight.text()))) {
                failures.add(capture.get("id").asString() + ": " + place);
            } else if (!ONLY_NEAR.containsKey(fixtureName + " " + capture.get("id").asString()) && !SHOWN_TWICE.equals(fixtureName + " " + capture.get("id").asString())) {
                MoonHighlightFinder.FoundInMoon back = finder.findInMoon(place.place().cfi(), highlight.highlightedText());
                if (!isAt(highlight, back.passage())) {
                    failures.add(capture.get("id").asString() + ": back at " + back);
                }
            }
            found++;
        }
        assertThat(failures).isEmpty();
        assertThat(found).isPositive();
    }

    private static boolean isAt(MoonAnnotationRecord highlight, MoonCfiConverter.MoonPassage passage) {
        return passage != null && passage.chapter() == highlight.chapter() && passage.split() == highlight.split() && passage.offset() == highlight.offset()
                && passage.text().equals(highlight.highlightedText());
    }

    /**
     * The very CFIs that Grimmory's reader gives the highlights of the phone when someone selects the same words: its code in Chromium said them
     * ({@code tools/reader-cfi}, 2026-12-31). Grimmory tells by the string whether it has a highlight already.
     */
    @ParameterizedTest
    @CsvSource(delimiter = ' ', value = {
            "alice-azw Z0 epubcfi(/6/2!/4/2,/3:0,/3:10)",
            "alice-azw Z1 epubcfi(/6/2!/4/34[pgepubid00004],/3:2,/3:22)",
            "alice-azw Z2 epubcfi(/6/2!/4/36,/2/1:0,/3:61)",
            "alice-azw Z3 epubcfi(/6/2!/4/42,/1:0,/1:53)",
            "alice-mobi A1 epubcfi(/6/12!/4/4/2/2/2,/1:3,/1:23)",
            "alice-mobi A2 epubcfi(/6/12!/4/8,/1:0,/1:62)",
            "alice-mobi A3 epubcfi(/6/12!/4/8,/1:220,/1:251)",
            "alice-mobi A4 epubcfi(/6/12!/4/30,/3:118,/3:123)",
            "alice-mobi A5 epubcfi(/6/12!/4/32,/1:0,/1:17)"})
    void aCapturedHighlightHasTheCfiThatTheReaderGivesIt(String fixtureName, String id, String cfi) {
        Device device = Device.open(fixtureName);
        JsonNode highlight = device.fixture.get("captures").valueStream().filter(capture -> capture.get("id").asString().equals(id)).findFirst().orElseThrow().get("parsed");
        assertThat(device.converter.toSelection(highlight.get("chapter").asInt(), highlight.get("split").asInt(), highlight.get("position").asInt(),
                highlight.get("length").asInt()).orElseThrow().cfi()).isEqualTo(cfi);
    }

    /**
     * What a position pushed to Moon+ says: Moon+ counts files by their size, too, and cuts the percent off. Only at the
     * start of a chapter, as in between it goes by its own text. XII starts at 32.65%, III at 0.185%.
     */
    @Test
    void moonGivesTheStartOfAChapterThePercentGrimmoryWouldPush() {
        Device device = Device.open("ulysses");
        List<String> compared = new ArrayList<>();
        for (JsonNode capture : device.fixture.get("captures")) {
            if (capture.get("kind").asString().equals("po")
                    && MoonPosition.parse(capture.get("raw").asString()) instanceof MoonPosition.Epub moon && moon.split() == 0 && moon.offset() == 0) {
                String cfi = device.converter.toCfi(moon.chapter(), 0, 0).orElseThrow().cfi();
                double percent = device.converter.fraction(cfi).orElseThrow() * 100;
                assertThat(MoonPosition.epub(moon.deviceId(), moon.chapter(), 0, 0, percent, null)).isEqualTo(moon);
                compared.add(capture.get("id").asString());
            }
        }
        assertThat(compared).contains("po-xii-start").hasSizeGreaterThan(2);
    }

    /** The spec's "Device findings": found on the same phone before the fixtures were captured. */
    @Test
    void theSpecsDevicePositionsConvertToTheirPassagesAndBack() {
        Device device = Device.open("pride-and-prejudice");
        assertThat(List.of(
                new Position("ch. 2, 396", 2, 0, 396, "I hope Mr. Bingley will like it, Lizzy."),
                new Position("ch. 2, 1346", 2, 0, 1346, "To-morrow fortnight."),
                new Position("ch. 1, 1919", 1, 0, 1919, "any of them, Mr. Bingle"),
                new Position("ch. 1, 1762", 1, 0, 1762, "\"I see no occasion for that")))
                .allSatisfy(position -> assertThat(device.problemWith(position)).as(position.id()).isNull());
    }

    private static List<Position> positions(JsonNode fixture) {
        List<Position> positions = new ArrayList<>();
        for (JsonNode capture : fixture.get("captures")) {
            JsonNode parsed = capture.get("parsed");
            String kind = capture.get("kind").asString();
            if (kind.equals("po") || kind.equals("probe")) {
                positions.add(new Position(capture.get("id").asString(), parsed.get("chapter").asInt(), parsed.get("split").asInt(),
                        parsed.get(kind.equals("po") ? "offset" : "position").asInt(),
                        kind.equals("po") ? "" : capture.get("text").asString().replace("<BR>", " ")));
            }
        }
        return positions;
    }

    private static final class Device {

        private final JsonNode fixture;
        private final SyncedBook book;
        private final MoonCfiConverter converter;

        private Device(JsonNode fixture, SyncedBook book) {
            this.fixture = fixture;
            this.book = book;
            this.converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
        }

        static Device open(String name) {
            JsonNode fixture = TestEpubs.deviceFixture(name);
            Path book = TestEpubs.deviceBook(fixture).orElse(null);
            assumeThat(book).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)",
                    fixture.at("/book/moonFileName").asString()).isNotNull();
            return new Device(fixture, name.startsWith("alice") ? SyncedMobi.read(book) : new SyncedEpub(EpubPackage.read(book)));
        }

        boolean isExact(Position position) {
            return converter.toCfi(position.chapter(), position.split(), position.offset()).orElseThrow().exact();
        }

        MoonPoint thereAndBack(Position position) {
            return converter.toCfi(position.chapter(), position.split(), position.offset())
                    .flatMap(reader -> converter.toMoon(reader.cfi(), position.chapter())).orElseThrow().start();
        }

        String problemWith(Position position) {
            ReaderPosition reader = converter.toCfi(position.chapter(), position.split(), position.offset()).orElse(null);
            if (reader == null) {
                return "unresolvable";
            }
            MoonRendered moon = MoonChapterText.of(MoonChapterAssembly.of(book.moonFiles()).chapter(position.chapter()).orElseThrow(), book.moonFiles(),
                    MoonRenderMode.DEFAULT).rendered(position.split());
            boolean exact = position.offset() <= moon.exactLength();
            if (reader.exact() != exact) {
                return reader + ", but exact is " + exact;
            }
            String text = textAt(reader);
            // Moon+'s own text from there on: what the probe or the page starts with.
            String shown = moon.text().substring(Math.min(position.offset(), moon.text().length()));
            String expected = visible(position.text().isEmpty() ? shown.substring(0, Math.min(30, shown.length())) : position.text());
            boolean picture = shown.startsWith("\uFFFC"); // a CFI has no character for it: the place is right behind it
            if (!picture && !visible(text).startsWith(expected)) {
                return reader.cfi() + " holds '" + text.substring(0, Math.min(40, text.length())) + "', not '" + expected + "'";
            }
            MoonPoint back = converter.toMoon(reader.cfi(), position.chapter()).map(MoonCfiConverter.MoonRange::start).orElse(null);
            // A CFI starts on a character a reader shows, so a line break or blank at the position is passed over.
            int offset = position.offset() + (int) IntStream.range(0, shown.length()).takeWhile(i -> isBlank(shown.charAt(i))).count();
            MoonPoint there = new MoonPoint(position.chapter(), position.split(), offset, exact);
            return there.equals(back) ? null : reader.cfi() + " is " + back + ", not " + there;
        }

        private String textAt(ReaderPosition reader) {
            int section = IntStream.range(0, book.sectionCount()).filter(i -> reader.cfi().startsWith("epubcfi(" + book.cfi(i) + "!"))
                    .findFirst().orElseThrow();
            ChapterText text = book.section(section).orElseThrow().text();
            int offset = new ChapterCfi(text).offset(EpubCfi.parse(reader.cfi()).orElseThrow().start()).orElseThrow();
            StringBuilder all = new StringBuilder();
            text.segments().forEach(segment -> all.append(segment.node().getWholeText()));
            return all.substring(offset);
        }

        private static boolean isBlank(char c) {
            return Character.isWhitespace(c) || c == '\u00A0';
        }

        /** Without blanks (Moon+ breaks lines where the file has none) and characters neither shows. */
        private static String visible(String text) {
            return text.replaceAll("[\\s\u00A0\uFEFF\u200A\u200B\u00AD\uFFFC]", "");
        }
    }
}
