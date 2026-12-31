package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.PlaceResults.Outcome;
import org.booklore.service.moonsync.position.epub.PlaceResults.Way;
import org.booklore.service.moonsync.position.epub.RandomPlaces.Conversions;
import org.booklore.service.moonsync.position.epub.RandomPlaces.Real;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Random pages of Grimmory's own reader, brought to Moon+. {@code tools/reader-cfi} ({@code just reader-cfi pages}) turned to them in Chromium
 * and wrote down what Grimmory saves there, a passage selected on the page, and the text that the browser has at the place. So here the reader's side
 * doesn't come from this library, as it does in {@link RandomPlacesTest}.
 *
 * <p>With the pages of the committed books ({@code moonsync/reader/pages/}), and those that are in {@code MOON_RANDOM_OUT} of the books in
 * {@code MOON_RANDOM_BOOKS}.
 */
class ReaderPagesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> OWN = List.of("ulysses.epub", "alice-azw.azw", "edge-cases.epub", "edge-cases-kf8.azw3", "edge-cases-mobi6.mobi",
            "edge-cases-mobi6-valid.mobi");
    /** Ulysses and Alice. The others are made to be odd. */
    private static final int REAL = 2;
    private static final int AROUND = 3000;
    /** A tenth of a percentage point: blanks at the start of a page. */
    private static final double SHARE_OFF = 0.001;

    /**
     * @param percentOff     by how many percentage points the reader gives another percentage for a page of the book, at most
     * @param withoutPercent how many pages Grimmory's sync gives none for
     */
    private record Checked(PlaceResults results, double percentOff, int withoutPercent) {
    }

    @Test
    void theReadersPagesAreAtTheSamePassageInMoon() throws IOException {
        List<Checked> books = new ArrayList<>();
        for (String name : OWN) {
            books.add(checkOwn(name, Real::new));
        }
        Path out = CampaignSettings.out();
        List<Path> others = CampaignSettings.books("epub|mobi|azw3?");
        books.addAll(others.parallelStream().filter(book -> Files.exists(pagesOf(out, book))).map(book -> check(book, pagesOf(out, book), Real::new)).toList());

        Files.writeString(out.resolve("reader-pages.txt"), "%d of %d books have pages%n".formatted(books.size() - OWN.size(), others.size()) + report(books), UTF_8);
        assertThat(books).extracting(Checked::results).allSatisfy(book -> assertThat(book.problems()).as("%s", book).isEmpty());
        assertThat(books.stream().limit(OWN.size()).mapToInt(book -> book.results().count(Outcome.HIDDEN_IN_MOON)).sum()).as("hidden by Moon+ only").isZero();
        assertThat(books.stream().limit(OWN.size()).mapToInt(book -> book.results().count(Outcome.SAME)).sum()).as("in the committed books").isGreaterThan(30);
        // In a real book, the reader and Grimmory's sync give a place about the same percentage. Not where pictures take up most pages of a file.
        assertThat(books.subList(0, REAL)).allSatisfy(book -> {
            assertThat(book.results().right(Way.PAGE_TO_MOON)).as("%s", book.results()).isEqualTo(10);
            assertThat(book.percentOff()).as("%s", book.results()).isLessThan(10);
        });
    }

    /** Someone highlights a passage in the reader and on the phone: Grimmory only knows that it is the same one when the CFIs are. */
    @ParameterizedTest
    @CsvSource({"ulysses.epub, 10", "alice-azw.azw, 10", "edge-cases-mobi6-valid.mobi, 6"})
    void aSelectionInTheReaderAndTheSameOneInMoonHaveTheSameCfi(String name, int withPlace) throws IOException {
        MoonCfiConverter converter = new MoonCfiConverter(SyncedBooks.read(TestEpubs.resource("moonsync/books/" + name)), MoonRenderMode.DEFAULT);
        MoonHighlightFinder finder = new MoonHighlightFinder(converter);
        int compared = 0;
        for (JsonNode page : JSON.readTree(Files.readString(TestEpubs.resource("moonsync/reader/pages/" + name + ".pages.json")))) {
            JsonNode selection = page.get("selection");
            if (selection.isNull()) {
                continue;
            }
            String cfi = selection.get("cfi").asString();
            MoonCfiConverter.MoonPassage passage = finder.findInMoon(cfi, selection.get("text").asString()).passage();
            if (passage != null) {
                assertThat(converter.toSelection(passage.chapter(), passage.split(), passage.offset(), passage.text().length()).orElseThrow().cfi()).isEqualTo(cfi);
                compared++;
            }
        }
        assertThat(compared).as("how many of the 10 have a place in Moon+").isEqualTo(withPlace);
    }

    /** There is nothing but text in it, but also what a browser takes for a part of an earlier page ({@code tools/reader-cfi/make_page_ends.py}). */
    @Test
    void aPageEndsWithTheLastTextOnIt() throws IOException {
        String name = "moonsync/reader/pages/page-ends.epub";
        assertThat(check(TestEpubs.resource(name), TestEpubs.resource(name + ".pages.json"), Real::new).results().problems()).isEmpty();
        for (JsonNode page : JSON.readTree(Files.readString(TestEpubs.resource(name + ".pages.json")))) {
            assertThat(EpubCfi.parse(page.get("cfi").asString()).orElseThrow().end().getLast()).matches(end -> !end.element(), page.get("cfi").asString());
        }
    }

    @Test
    void noticesPagesThatAreOff() throws IOException {
        for (String name : OWN.subList(0, REAL)) {
            PlaceResults results = checkOwn(name, book -> new RandomPlacesTest.Off(new Real(book), 200, 0)).results();
            assertThat(results.right(Way.PAGE_TO_MOON)).as(name).isZero();
            assertThat(results.count(Way.PAGE_TO_MOON, Outcome.WRONG)).as(name).isGreaterThan(3);
        }
    }

    /** None of them passes for a page that Moon+ doesn't have. */
    @Test
    void noticesLostPages() throws IOException {
        for (String name : OWN) {
            PlaceResults real = checkOwn(name, Real::new).results();
            PlaceResults lost = checkOwn(name, book -> new RandomPlacesTest.Lost(new Real(book))).results();
            assertThat(lost.count(Way.PAGE_TO_MOON, Outcome.NO_PLACE)).as(name).isEqualTo(real.count(Way.PAGE_TO_MOON, Outcome.NO_PLACE));
            assertThat(lost.right(Way.PAGE_TO_MOON)).as(name).isZero();
        }
    }

    private static Checked checkOwn(String name, Function<SyncedBook, Conversions> conversions) throws IOException {
        return check(TestEpubs.resource("moonsync/books/" + name), TestEpubs.resource("moonsync/reader/pages/" + name + ".pages.json"), conversions);
    }

    private static Path pagesOf(Path folder, Path book) {
        return folder.resolve(book.getFileName() + ".pages.json");
    }

    private static Checked check(Path path, Path pages, Function<SyncedBook, Conversions> conversions) {
        PlaceResults results = new PlaceResults(path);
        double percentOff = 0;
        int withoutPercent = 0;
        try {
            SyncedBook book = SyncedBooks.read(path);
            Passages passages = Passages.of(path);
            if (passages.unsupportedReason().isPresent()) {
                results.unsupported(passages.unsupportedReason().get());
                return new Checked(results, 0, 0);
            }
            MoonCfiConverter converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
            Conversions tested = conversions.apply(book);
            RandomPlaces places = new RandomPlaces(book, passages, tested, results);
            JsonNode all = JSON.readTree(Files.readString(pages));
            for (JsonNode page : all) {
                all.valueStream().filter(later -> isLater(later, page)).forEach(later -> endsBefore(page, later, converter, passages, results));
            }
            for (JsonNode page : all) {
                String cfi = page.get("cfi").asString();
                places.attempt(Way.PAGE_TO_MOON, cfi, () -> places.staysInItsChapter(Way.PAGE_TO_MOON, cfi));
                places.attempt(Way.PAGE_TO_MOON, cfi, () -> toMoon(page, cfi, tested, passages, places, results));
                OptionalDouble fraction = converter.fraction(cfi);
                if (fraction.isPresent()) {
                    if (!passages.hasSameLength(cfi)) {
                        results.notTried("a percentage in a file whose lines end with a carriage return");
                    } else if (!isShare(page, fraction.getAsDouble())) {
                        results.wrong(Way.PAGE_TO_MOON, "%s: %.2f%% of the book, but its file goes from %.2f%% to %.2f%%, and %.1f%% of that come before it".formatted(
                                cfi, fraction.getAsDouble() * 100, page.get("sectionFrom").asDouble() * 100, page.get("sectionTo").asDouble() * 100, page.get("share").asDouble() * 100));
                    }
                    percentOff = Math.max(percentOff, percentOff(page, fraction.getAsDouble()));
                } else {
                    withoutPercent++;
                }
                JsonNode selection = page.get("selection");
                if (!selection.isNull() && !selection.get("text").asString().isEmpty()) {
                    places.attempt(Way.HIGHLIGHT_TO_MOON, selection.toString(), () -> places.highlightToMoon(selection.get("cfi").asString(), selection.get("text").asString()));
                }
            }
        } catch (MobiContentException | EpubContentException e) {
            results.unsupported(e.getMessage());
        } catch (IOException | RuntimeException e) {
            results.failed(Way.PAGE_TO_MOON, "the book", e);
        }
        return new Checked(results, percentOff, withoutPercent);
    }

    private static boolean isLater(JsonNode later, JsonNode page) {
        return later.get("section").asInt() == page.get("section").asInt() && later.get("from").isNumber() && page.get("to").isNumber()
                && later.get("from").asDouble() >= page.get("to").asDouble();
    }

    /** Someone who has read on from there isn't on the page any more. Except that a picture can be next to it, before the text that goes around it. */
    private static void endsBefore(JsonNode page, JsonNode later, MoonCfiConverter converter, Passages passages, PlaceResults results) {
        String cfi = page.get("cfi").asString();
        String next = later.get("cfi").asString();
        if (!cfi.equals(next) && converter.covers(cfi, next)) {
            if (passages.endsWithPicture(cfi)) {
                results.notTried("whether a page ends before a later one, as it ends with a picture");
            } else if (passages.areInOneTable(cfi, next)) {
                results.notTried("whether a page ends before a later one, as both are in a table, which can be wider than a page");
            } else {
                results.wrong(Way.PAGE_TO_MOON, "the page " + cfi + " goes on up to the later one " + next);
            }
        }
    }

    private static void toMoon(JsonNode page, String cfi, Conversions tested, Passages passages, RandomPlaces places, PlaceResults results) {
        String before = page.get("before").asString();
        String after = page.get("after").asString();
        MoonPoint point = tested.toMoon(cfi).orElse(null);
        int section = page.get("section").asInt();
        List<Integer> pictures = page.get("pictures").valueStream().map(JsonNode::asInt).toList();
        if (point == null) {
            withoutPlace(cfi, section, pictures, passages, places, cfi + " \"" + after + "\"");
            return;
        }
        String what = "%s \"%s\" | %d@%d#%d \"%s\"".formatted(cfi, after, point.chapter(), point.split(), point.offset(),
                passages.onPhone(point.chapter(), point.split(), point.offset()));
        String why = places.whyUncertain(point.chapter(), point.split(), point.offset());
        Optional<Boolean> atPicture = passages.isAtFirstPicture(pictures, section, point.chapter(), point.split(), point.offset());
        if (atPicture.isPresent() && (!atPicture.get() || before.isEmpty() && after.isEmpty()
                || passages.isPictureAtTheEnd(before, section, point.chapter(), point.split(), point.offset()))) {
            OptionalInt distance = atPicture.get() ? OptionalInt.of(0) : OptionalInt.empty();
            results.compared(Way.PAGE_TO_MOON, distance, point.exact(), why, "not at the picture that the page starts with, " + what);
            return;
        }
        // Which picture is where goes by the library, so the text around it counts, too.
        // The reader can name the picture right before the page itself.
        boolean startsWithText = pictures.isEmpty() || atPicture.isEmpty() && passages.knowsPictures(point.chapter(), point.split());
        if (startsWithText && !after.isEmpty() && !passages.namesPicture(cfi) && passages.isBeforePictures(cfi, point.chapter(), point.split(), point.offset())) {
            results.compared(Way.PAGE_TO_MOON, OptionalInt.empty(), point.exact(), why, "at a picture before the page, " + what);
            return;
        }
        if (before.isEmpty() && after.isEmpty()) {
            // With pictures of which Moon+ shows none, or it can't be told which is which.
            if (passages.isAtSectionWithoutText(section, point.chapter(), point.split(), point.offset())) {
                results.right(Way.PAGE_TO_MOON, Outcome.NO_TEXT, point.exact(), why, what);
            } else {
                results.wrong(Way.PAGE_TO_MOON, "in another file: " + what);
            }
            return;
        }
        OptionalInt distance = passages.distance(cfi, before, after, point.chapter(), point.split(), point.offset(), AROUND);
        // The browser said what it hides, so this is text that only Moon+ does: it goes to what comes after it. That the CFI leads to that text goes by the
        // browser, too.
        if (!distance.equals(OptionalInt.of(0)) && passages.isReadAs(cfi, before, after)
                && passages.isSameWithoutHidden(cfi, point.chapter(), point.split(), point.offset())) {
            results.right(Way.PAGE_TO_MOON, Outcome.HIDDEN_IN_MOON, point.exact(), why, what);
            return;
        }
        results.compared(Way.PAGE_TO_MOON, distance, point.exact(), why, what);
    }

    /** Not by the converter, which can be wrong about it. */
    private static void withoutPlace(String cfi, int section, List<Integer> pictures, Passages passages, RandomPlaces places, String what) {
        if (!passages.knowsPlacesIn(section)) {
            places.noPlace(Way.PAGE_TO_MOON, false, RandomPlaces.WITHOUT_PLACES, what);
        } else if (!passages.hasPlaces(cfi)) {
            places.noPlace(Way.PAGE_TO_MOON, !passages.isKnownOrUncertain(cfi), "the reader's text of the file isn't certain", what);
        } else if (passages.namesSeveralPlaces(cfi)) {
            // The reader names an element, and no range, for a page with only a picture. That can be the whole body.
            places.noPlace(Way.PAGE_TO_MOON, false, "the CFI only names an element with several places", what);
        } else {
            places.noPlace(Way.PAGE_TO_MOON, passages.isAPictureInMoon(pictures, section) || passages.isStartInMoon(cfi) || !passages.coveredInMoon(cfi).isEmpty(),
                    "Moon+ has neither the text nor a picture", what);
        }
    }

    /**
     * By the reader's own sizes of the files, and by how many characters the browser has before the page in the file. The reader itself counts pages within a file
     * and not characters, so its own percentage is another one.
     */
    private static boolean isShare(JsonNode page, double fraction) {
        double from = page.get("sectionFrom").asDouble();
        return Math.abs(from + page.get("share").asDouble() * (page.get("sectionTo").asDouble() - from) - fraction) < SHARE_OFF;
    }

    /** From the page's start and end, between which the place of its first character has to be. */
    private static double percentOff(JsonNode page, double fraction) {
        return 100 * Math.max(0, Math.max(page.get("from").asDouble() - fraction, fraction - page.get("to").asDouble()));
    }

    private static String report(List<Checked> books) {
        Map<Integer, Integer> off = new TreeMap<>();
        books.forEach(book -> off.merge((int) Math.ceil(book.percentOff()), 1, Integer::sum));
        StringBuilder report = new StringBuilder(PlaceResults.report("Pages of the reader", books.stream().map(Checked::results).toList()));
        report.append("Percentages, at most so many points off in a page of the book: number of books\n").append(off).append('\n')
                .append(books.stream().mapToInt(Checked::withoutPercent).sum()).append(" pages without a percentage\n");
        books.stream().filter(book -> book.percentOff() > 1).forEach(book -> report.append("%s: %.1f%n".formatted(book.results(), book.percentOff())));
        return report.toString();
    }
}
