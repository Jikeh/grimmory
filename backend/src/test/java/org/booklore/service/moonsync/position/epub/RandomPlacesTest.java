package org.booklore.service.moonsync.position.epub;

import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPassage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.MoonPoint;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter.ReaderPosition;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.Found;
import org.booklore.service.moonsync.position.epub.MoonHighlightFinder.FoundInMoon;
import org.booklore.service.moonsync.position.epub.PlaceResults.Outcome;
import org.booklore.service.moonsync.position.epub.PlaceResults.Way;
import org.booklore.service.moonsync.position.epub.RandomPlaces.Conversions;
import org.booklore.service.moonsync.position.epub.RandomPlaces.Real;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Random places and highlights all over many books, both ways ({@link RandomPlaces}): where the converter is certain, both ends have to be
 * at the same passage. With Ulysses and Alice, and every EPUB and MOBI-family book under the folder {@code MOON_RANDOM_BOOKS}, if that is
 * set: {@code just api test-moon-random}.
 *
 * <p>It says nothing about whether Moon+ shows a chapter as {@link MoonChapterText} has it, which only a phone does, or the reader a
 * file as {@link ReaderText} has it: see {@link ReaderPagesTest}.
 */
class RandomPlacesTest {

    /** With an error, in each book and way. */
    private static final int TRIED = 30;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<Path> OWN = List.of(TestEpubs.resource("moonsync/books/ulysses.epub"), TestEpubs.resource("moonsync/books/alice-azw.azw"));

    @Test
    void randomPlacesAreAtTheSamePassageOnBothSides() throws IOException {
        List<PlaceResults> books = books().parallelStream().map(path -> RandomPlaces.check(path, number("MOON_RANDOM_PLACES", 50), number("MOON_RANDOM_SEED", 1))).toList();

        Files.writeString(out().resolve("report.txt"), PlaceResults.report("Random places, seed " + number("MOON_RANDOM_SEED", 1), books), UTF_8);
        for (PlaceResults book : books) {
            JSON.writeValue(out().resolve(book + ".places.json"), book.readerPlaces());
        }
        assertThat(books).allSatisfy(book -> assertThat(book.problems()).as("%s", book).isEmpty());
    }

    /** Where the reports go, and what {@code tools/reader-cfi} reads and writes: {@code MOON_RANDOM_OUT}, if that is set. */
    static Path out() throws IOException {
        String folder = System.getenv("MOON_RANDOM_OUT");
        return Files.createDirectories(folder == null || folder.isBlank() ? Path.of("build", "reports", "moon-random") : Path.of(folder));
    }

    static List<Path> books() throws IOException {
        List<Path> books = new ArrayList<>(OWN);
        String folder = System.getenv("MOON_RANDOM_BOOKS");
        if (folder != null && !folder.isBlank()) {
            try (Stream<Path> files = Files.walk(Path.of(folder))) {
                files.filter(file -> file.toString().toLowerCase(Locale.ROOT).matches(".*\\.(epub|mobi|azw3?)")).sorted().forEach(books::add);
            }
        }
        return books;
    }

    private static int number(String variable, int otherwise) {
        return Integer.parseInt(Optional.ofNullable(System.getenv(variable)).filter(value -> !value.isBlank()).orElse(String.valueOf(otherwise)));
    }

    /**
     * That it finds nothing has to mean something: one character is the smallest error there is. A few places are still right with it, as
     * between the last letter of a word and the blank after it.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, -1, 200})
    void noticesPlacesThatAreOff(int characters) {
        assertThat(OWN).allSatisfy(path -> assertNoticed(path, real -> new Off(real, characters, 0)));
    }

    @Test
    void noticesPlacesInTheNextChapter() {
        assertThat(OWN).allSatisfy(path -> assertNoticed(path, real -> new Off(real, 0, 1)));
    }

    private interface Mistake {
        Conversions in(Real real);
    }

    private static void assertNoticed(Path path, Mistake mistake) {
        SyncedBook book = SyncedBooks.read(path);
        PlaceResults results = new PlaceResults(path.getFileName().toString());
        new RandomPlaces(book, Passages.of(path), mistake.in(new Real(book)), results).check(TRIED, new Random(1));
        for (Way way : List.of(Way.PLACE_TO_GRIMMORY, Way.PLACE_TO_MOON, Way.HIGHLIGHT_TO_GRIMMORY, Way.HIGHLIGHT_TO_MOON)) {
            int right = Stream.of(Outcome.SAME, Outcome.SAME_WITHOUT_HIDDEN, Outcome.SAME_THOUGH_UNCERTAIN).mapToInt(outcome -> results.count(way, outcome)).sum();
            assertThat(right).as("%s taken for right, %s", way, path.getFileName()).isLessThan(TRIED * 3 / 10);
        }
        assertThat(results.count(Outcome.WRONG)).isGreaterThan(2 * TRIED);
    }

    /** Everything a few characters further on, or some chapters. */
    private record Off(Real real, int characters, int chapters) implements Conversions {

        @Override
        public Optional<ReaderPosition> toReader(int chapter, int split, int offset) {
            return real.toReader(chapter + chapters, split, Math.max(0, offset + characters));
        }

        @Override
        public Optional<MoonPoint> toMoon(String cfi) {
            return real.toMoon(cfi).map(at -> new MoonPoint(at.chapter() + chapters, at.split(), Math.max(0, at.offset() + characters), at.exact()))
                    .filter(at -> exists(at.chapter(), at.split()));
        }

        /** Its own text there, as the finder goes by the text when that is another one. */
        @Override
        public Found toReader(MoonAnnotationRecord highlight) {
            String shown = real.converter().textInMoon(highlight.chapter() + chapters, highlight.split()).orElse("");
            int start = (int) Math.max(0, highlight.offset() + characters);
            int end = Math.min(shown.length(), start + highlight.length());
            return start >= end ? new Found(null, MoonHighlightFinder.Failure.NO_PLACE)
                    : real.toReader(RandomPlaces.record(highlight.chapter() + chapters, highlight.split(), start, shown.substring(start, end)));
        }

        @Override
        public FoundInMoon toMoon(String cfi, String text) {
            FoundInMoon found = real.toMoon(cfi, text);
            MoonPassage at = found.passage();
            return at == null || !exists(at.chapter() + chapters, at.split()) ? new FoundInMoon(null, MoonHighlightFinder.Failure.NO_PLACE)
                    : new FoundInMoon(new MoonPassage(at.chapter() + chapters, at.split(), Math.max(0, at.offset() + characters), at.text(), at.exact()), null);
        }

        private boolean exists(int chapter, int split) {
            return real.converter().textInMoon(chapter, split).isPresent();
        }
    }
}
