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
import java.util.List;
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
    private static final List<Way> WAYS = List.of(Way.PLACE_TO_GRIMMORY, Way.PLACE_TO_MOON, Way.HIGHLIGHT_TO_GRIMMORY, Way.HIGHLIGHT_TO_MOON);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<Path> OWN = List.of(TestEpubs.resource("moonsync/books/ulysses.epub"), TestEpubs.resource("moonsync/books/alice-azw.azw"));

    @Test
    void randomPlacesAreAtTheSamePassageOnBothSides() throws IOException {
        List<Path> paths = Stream.concat(OWN.stream(), CampaignSettings.books("epub|mobi|azw3?").stream()).toList();
        List<PlaceResults> books = paths.parallelStream().map(path -> RandomPlaces.check(path, CampaignSettings.number("MOON_RANDOM_PLACES", 50), CampaignSettings.number("MOON_RANDOM_SEED", 1))).toList();

        Files.writeString(CampaignSettings.out().resolve("report.txt"), PlaceResults.report("Random places, seed " + CampaignSettings.number("MOON_RANDOM_SEED", 1), books), UTF_8);
        for (PlaceResults book : books) {
            JSON.writeValue(CampaignSettings.out().resolve(book + ".places.json"), book.readerPlaces());
        }
        assertThat(books).allSatisfy(book -> assertThat(book.problems()).as("%s", book).isEmpty());
        // Of other books, the report counts those that aren't supported, and places that the other side doesn't have.
        assertThat(books.subList(0, OWN.size())).allSatisfy(book -> assertThat(WAYS).allSatisfy(way ->
                assertThat(book.right(way)).as("%s in %s", way, book).isGreaterThanOrEqualTo(book.total() / WAYS.size() * 8 / 10).isPositive()));
    }

    /**
     * That it finds nothing has to mean something: one character is the smallest error there is. Some places are still right with it: one back from the first
     * letter of a word is the blank before it, and there is none from the start of a chapter.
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

    @Test
    void noticesLostPlaces() {
        assertThat(OWN).allSatisfy(path -> assertNoticed(path, Lost::new));
    }

    @Test
    void noticesPagesThatStartWithPicturesAndAreOffOrLost() {
        Path withPictures = OWN.getLast();
        assertThat(pictures(withPictures, real -> real).right(Way.PLACE_TO_GRIMMORY)).isPositive();
        for (Mistake mistake : List.<Mistake>of(Lost::new, real -> new Off(real, 200, 0))) {
            PlaceResults results = pictures(withPictures, mistake);
            assertThat(results.count(Way.PLACE_TO_GRIMMORY, Outcome.WRONG)).isGreaterThan(TRIED / 2);
        }
    }

    private static PlaceResults pictures(Path path, Mistake mistake) {
        SyncedBook book = SyncedBooks.read(path);
        PlaceResults results = new PlaceResults(path);
        new RandomPlaces(book, Passages.of(path), mistake.in(new Real(book)), results).startsWithoutText(TRIED, new Random(1));
        return results;
    }

    private interface Mistake {
        Conversions in(Real real);
    }

    private static void assertNoticed(Path path, Mistake mistake) {
        SyncedBook book = SyncedBooks.read(path);
        PlaceResults results = new PlaceResults(path);
        new RandomPlaces(book, Passages.of(path), mistake.in(new Real(book)), results).check(TRIED, new Random(1));
        for (Way way : WAYS) {
            assertThat(results.right(way)).as("%s taken for right, %s", way, path.getFileName()).isLessThan(TRIED / 2);
            assertThat(results.count(way, Outcome.WRONG)).as("%s noticed, %s", way, path.getFileName()).isGreaterThan(TRIED * 3 / 10);
        }
    }

    /** Nothing has a place. */
    record Lost(Real real) implements Conversions {

        @Override
        public Optional<ReaderPosition> toReader(int chapter, int split, int offset) {
            return Optional.empty();
        }

        @Override
        public Optional<MoonPoint> toMoon(String cfi) {
            return Optional.empty();
        }

        @Override
        public Found toReader(MoonAnnotationRecord highlight) {
            return new Found(null, MoonHighlightFinder.Failure.NO_PLACE);
        }

        @Override
        public FoundInMoon toMoon(String cfi, String text) {
            return new FoundInMoon(null, MoonHighlightFinder.Failure.NO_PLACE);
        }
    }

    /** Everything a few characters further on, or some chapters. */
    record Off(Real real, int characters, int chapters) implements Conversions {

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
