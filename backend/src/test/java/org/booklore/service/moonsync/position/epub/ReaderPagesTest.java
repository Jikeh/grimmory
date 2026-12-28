package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.PlaceResults.Outcome;
import org.booklore.service.moonsync.position.epub.PlaceResults.Way;
import org.booklore.service.moonsync.position.mobi.MobiContentException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.TreeMap;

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
    private static final int AROUND = 3000;

    /** @param percentOff by how many percentage points the reader gives another percentage for the page, by book */
    private record Checked(PlaceResults results, double percentOff) {
    }

    @Test
    void theReadersPagesAreAtTheSamePassageInMoon() throws IOException {
        List<Checked> books = new ArrayList<>();
        for (String name : OWN) {
            books.add(check(TestEpubs.resource("moonsync/books/" + name), TestEpubs.resource("moonsync/reader/pages/" + name + ".pages.json")));
        }
        Path out = RandomPlacesTest.out();
        List<Path> others = RandomPlacesTest.books().stream().filter(book -> Files.exists(pagesOf(out, book))).toList();
        books.addAll(others.parallelStream().map(book -> check(book, pagesOf(out, book))).toList());

        Files.writeString(out.resolve("reader-pages.txt"), report(books), UTF_8);
        assertThat(books).extracting(Checked::results).allSatisfy(book -> assertThat(book.problems()).as("%s", book).isEmpty());
        assertThat(books.stream().limit(OWN.size()).mapToInt(book -> book.results().count(Outcome.SAME)).sum()).as("in the committed books").isGreaterThan(30);
    }

    private static Path pagesOf(Path folder, Path book) {
        return folder.resolve(book.getFileName() + ".pages.json");
    }

    private static Checked check(Path path, Path pages) {
        PlaceResults results = new PlaceResults(path.getFileName().toString());
        double percentOff = 0;
        try {
            SyncedBook book = SyncedBooks.read(path);
            Passages passages = Passages.of(path);
            if (passages.unsupportedReason().isPresent()) {
                results.unsupported(passages.unsupportedReason().get());
                return new Checked(results, 0);
            }
            MoonCfiConverter converter = new MoonCfiConverter(book, MoonRenderMode.DEFAULT);
            RandomPlaces places = new RandomPlaces(book, passages, new RandomPlaces.Real(book), results);
            for (JsonNode page : JSON.readTree(Files.readString(pages))) {
                String cfi = page.get("cfi").asString();
                places.attempt(cfi, () -> toMoon(page, cfi, converter, passages, places, results));
                percentOff = Math.max(percentOff, percentOff(page, converter.fraction(cfi)));
                JsonNode selection = page.get("selection");
                if (!selection.isNull() && !selection.get("text").asString().isEmpty()) {
                    places.attempt(selection.toString(), () -> places.highlightToMoon(selection.get("cfi").asString(), selection.get("text").asString()));
                }
            }
        } catch (MobiContentException | EpubContentException e) {
            results.unsupported(e.getMessage());
        } catch (IOException | RuntimeException e) {
            results.failed("the book", new IllegalStateException(e));
        }
        return new Checked(results, percentOff);
    }

    private static void toMoon(JsonNode page, String cfi, MoonCfiConverter converter, Passages passages, RandomPlaces places,
                               PlaceResults results) {
        String before = page.get("before").asString();
        String after = page.get("after").asString();
        MoonPoint point = converter.startInMoon(cfi, MoonCfiConverter.NO_CHAPTER).orElse(null);
        if (point == null) {
            results.noPlace(Way.PAGE_TO_MOON, converter.leadsToAPlace(cfi) ? "Moon+ doesn't have the text" : "the CFI only names a picture, or the whole file",
                    cfi + " \"" + after + "\"");
            return;
        }
        String what = "%s \"%s\" | %d@%d#%d \"%s\"".formatted(cfi, after, point.chapter(), point.split(), point.offset(),
                passages.onPhone(point.chapter(), point.split(), point.offset()));
        if (page.get("picture").asBoolean() && passages.isPictureOnPhone(point.chapter(), point.split(), point.offset())) {
            boolean same = isEndOfOther(before, passages.beforeOnPhone(point.chapter(), point.split(), point.offset()));
            results.is(Way.PAGE_TO_MOON, same ? Outcome.SAME : Outcome.WRONG, "a picture, " + what);
            return;
        }
        if (before.isEmpty() && after.isEmpty()) {
            results.is(Way.PAGE_TO_MOON, Outcome.NO_TEXT, what);
            return;
        }
        OptionalInt distance = passages.distance(before, after, point.chapter(), point.split(), point.offset(), AROUND);
        // The browser said what it hides, so this is text that only Moon+ does: it goes to what comes after it.
        if (!distance.equals(OptionalInt.of(0)) && passages.isSameWithoutHidden(cfi, point.chapter(), point.split(), point.offset())) {
            results.is(Way.PAGE_TO_MOON, Outcome.SAME_WITHOUT_HIDDEN, what);
            return;
        }
        results.compared(Way.PAGE_TO_MOON, distance, point.exact(), places.whyUncertain(point.chapter(), point.split(), point.offset()), what);
    }

    /** Of the text before a place: a file or a chapter can start in it. */
    private static boolean isEndOfOther(String a, String b) {
        return a.endsWith(b) || b.endsWith(a);
    }

    /** From the page's start and end, between which the place of its first character has to be. */
    private static double percentOff(JsonNode page, OptionalDouble fraction) {
        return fraction.isEmpty() ? 0 : 100 * Math.max(0, Math.max(page.get("from").asDouble() - fraction.getAsDouble(), fraction.getAsDouble() - page.get("to").asDouble()));
    }

    private static String report(List<Checked> books) {
        Map<Integer, Integer> off = new TreeMap<>();
        books.forEach(book -> off.merge((int) Math.ceil(book.percentOff()), 1, Integer::sum));
        StringBuilder report = new StringBuilder(PlaceResults.report("Pages of the reader", books.stream().map(Checked::results).toList()));
        report.append("Percentages, at most so many points off in a page of the book: number of books\n").append(off).append('\n');
        books.stream().filter(book -> book.percentOff() > 1).forEach(book -> report.append("%s: %.1f%n".formatted(book.results(), book.percentOff())));
        return report.toString();
    }
}
