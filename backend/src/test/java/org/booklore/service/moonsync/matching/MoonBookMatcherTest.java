package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.MoonFile;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.booklore.service.moonsync.matching.MoonMatchStrategy.FILE_NAME;
import static org.booklore.service.moonsync.matching.MoonMatchStrategy.FUZZY_TITLE_AUTHOR;
import static org.booklore.service.moonsync.matching.MoonMatchStrategy.TITLE_AUTHOR;

class MoonBookMatcherTest {

    private static final Instant MONDAY = Instant.parse("2026-12-21T20:00:00Z");
    private static final Instant TUESDAY = Instant.parse("2026-12-22T20:00:00Z");

    // --- readsync's tests/unit/test_matching.py

    @Test
    void theFileNameDecidesBeforeTheTitle() {
        MoonMatches matches = match(
                List.of(moon("Network Troubleshooting Tools - Joseph D Sloan.epub")),
                file(1, "Network Troubleshooting Tools - Joseph D Sloan.epub", "Network Troubleshooting Tools", "Joseph D Sloan"));

        assertThat(matches.found()).containsExactly(
                new MoonMatch("Network Troubleshooting Tools - Joseph D Sloan.epub", 1, FILE_NAME, 1.0));
        assertThat(matches.unmatched()).isEmpty();
    }

    @Test
    void aKnownMatchIsNotScoredAgain() {
        MoonMatch known = new MoonMatch("1984 - George Orwell.epub", 2, FUZZY_TITLE_AUTHOR, 0.93);

        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("1984 - George Orwell.epub")),
                List.of(file(2, "other.epub", "Something Completely Different", "Nobody"),
                        file(3, "1984.epub", "1984", "George Orwell")),
                List.of(known));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).isEmpty();
    }

    @Test
    void twoEquallyGoodBooksAreNotGuessedBetween() {
        MoonMatches matches = match(List.of(moon("1984 - George Orwell.epub")),
                file(1, "a.epub", "1984", "George Orwell"),
                file(2, "b.epub", "1984", "George Orwell"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsEntry("1984 - George Orwell.epub", Reason.AMBIGUOUS);
    }

    @Test
    void anUnrelatedBookIsNotMatched() {
        MoonMatches matches = match(List.of(moon("1984 - George Orwell.epub")),
                file(1, "a.epub", "A Completely Unrelated Title", "Nobody"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsEntry("1984 - George Orwell.epub", Reason.NO_CANDIDATE);
    }

    @Test
    void aFileNameThatIsNotThereIsNotMatched() {
        MoonMatches matches = match(List.of(moon("Unknown Book.epub")), file(1, "Known Book.epub", null, null));

        assertThat(matches.unmatched()).containsExactly(Map.entry("Unknown Book.epub", Reason.NO_CANDIDATE));
    }

    // --- the margin

    @Test
    void aFuzzyMatchNeedsAClearLead() {
        // rapidfuzz: 0.986 and 0.986, then 0.986 and 0.950.
        MoonMatches close = match(List.of(moon("The Hitchhikers Guide to the Galaxy.epub")),
                file(1, "a.epub", "The Hitchhikers Guide to the Galaxys", null),
                file(2, "b.epub", "The Hitchhiker Guide to the Galaxy", null));
        MoonMatches clear = match(List.of(moon("The Hitchhikers Guide to the Galaxy.epub")),
                file(1, "a.epub", "The Hitchhikers Guide to the Galaxys", null),
                file(2, "b.epub", "The Hitchhikers Guide to a Galaxy", null));

        assertThat(close.unmatched()).containsEntry("The Hitchhikers Guide to the Galaxy.epub", Reason.AMBIGUOUS);
        assertThat(clear.found()).singleElement().satisfies(match -> {
            assertThat(match.bookFileId()).isEqualTo(1);
            assertThat(match.strategy()).isEqualTo(FUZZY_TITLE_AUTHOR);
            assertThat(match.confidence()).isBetween(0.9, 0.9999);
        });
    }

    // --- the copy number

    @Test
    void theCopyNumberOnThePhoneIsIgnored() {
        assertThat(match(List.of(moon("dune_230.epub")), file(1, "Dune.epub", null, null)).found())
                .containsExactly(new MoonMatch("dune_230.epub", 1, FILE_NAME, 1.0));
    }

    @Test
    void aFileWithTheSameNumberComesFirst() {
        MoonMatches matches = match(List.of(moon("Naruto_2.epub")),
                file(1, "Naruto.epub", null, null),
                file(2, "Naruto_2.epub", null, null));

        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto_2.epub", 2, FILE_NAME, 1.0));
    }

    // --- the format

    @Test
    void theExtensionPicksTheFileWithinTheBook() {
        GrimmoryBookFile pdf = new GrimmoryBookFile(1, 7, true, true, new BookIdentity("Dune.pdf", "Dune", "Frank Herbert", null));
        GrimmoryBookFile epub = new GrimmoryBookFile(2, 7, false, true, new BookIdentity("Dune.epub", "Dune", "Frank Herbert", null));

        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune - Frank Herbert.epub"), moon("Dune - Frank Herbert.pdf")), List.of(pdf, epub), List.of());

        assertThat(matches.found()).containsExactlyInAnyOrder(
                new MoonMatch("Dune - Frank Herbert.epub", 2, TITLE_AUTHOR, 1.0),
                new MoonMatch("Dune - Frank Herbert.pdf", 1, TITLE_AUTHOR, 1.0));
    }

    @Test
    void aBookWithoutThatFormatIsNotMatched() {
        MoonMatches matches = match(List.of(moon("Dune.mobi")), file(1, "Dune.epub", "Dune", "Frank Herbert"));

        assertThat(matches.unmatched()).containsEntry("Dune.mobi", Reason.NO_CANDIDATE);
    }

    @Test
    void twoBooksWithOneTitleAreToldApartByTheirFiles() {
        MoonMatches matches = match(
                List.of(moon("TEST - Alices Adventures in Wonderland AZW.azw"), moon("TEST - Alices Adventures in Wonderland MOBI.mobi")),
                file(316, "TEST - Alices Adventures in Wonderland AZW.azw", "Alice's Adventures in Wonderland", "Lewis Carroll"),
                file(317, "TEST - Alices Adventures in Wonderland MOBI.mobi", "Alice's Adventures in Wonderland", "Lewis Carroll"));

        assertThat(matches.found()).extracting(MoonMatch::bookFileId).containsExactlyInAnyOrder(316L, 317L);
        assertThat(matches.found()).extracting(MoonMatch::strategy).containsOnly(FILE_NAME);
    }

    @Test
    void ofTwoFilesOfOneFormatThePrimaryOneStandsForTheBook() {
        GrimmoryBookFile first = new GrimmoryBookFile(1, 7, false, true, new BookIdentity("dune-old.epub", "Dune", null, null));
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, new BookIdentity("dune-new.epub", "Dune", null, null));

        assertThat(MoonBookMatcher.match(List.of(moon("Dune.epub")), List.of(first, primary), List.of()).found())
                .containsExactly(new MoonMatch("Dune.epub", 2, TITLE_AUTHOR, 1.0));
    }

    @Test
    void ofTwoFilesWithOneNameInDifferentFoldersThePrimaryOneStandsForTheBook() {
        BookIdentity identity = new BookIdentity("Dune.epub", "Something else", null, null);
        GrimmoryBookFile first = new GrimmoryBookFile(1, 7, false, true, identity);
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, identity);
        GrimmoryBookFile otherBook = new GrimmoryBookFile(3, 8, true, true, identity);

        assertThat(match(List.of(moon("Dune.epub")), first, primary).found()).containsExactly(new MoonMatch("Dune.epub", 2, FILE_NAME, 1.0));
        assertThat(match(List.of(moon("Dune.epub")), first, primary, otherBook).unmatched()).containsExactly(Map.entry("Dune.epub", Reason.AMBIGUOUS));
    }

    // --- two Moon+ files for one book file

    @Test
    void theCopyReadLastWins() {
        MoonMatches matches = match(List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                file(1, "Dune.epub", "Dune", null));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, FILE_NAME, 1.0));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.OLDER_COPY));
    }

    @Test
    void aCopyWithoutAPositionLosesToOneThatHasIt() {
        MoonMatches matches = match(
                List.of(new MoonBookFile("Dune.epub", null, TUESDAY), moon("Dune_230.epub", MONDAY)),
                file(1, "Dune.epub", "Dune", null));

        assertThat(matches.found()).extracting(MoonMatch::moonFileName).containsExactly("Dune_230.epub");
    }

    @Test
    void aTitleCannotTakeTheFileOfAName() {
        // On its title alone "Dune Messiah" is 0.93 like "Dune", and it was read last.
        MoonMatches matches = match(List.of(moon("Dune Messiah - Frank Herbert.epub", TUESDAY), moon("Dune.epub", MONDAY)),
                file(1, "Dune.epub", "Dune", "Frank Herbert"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, FILE_NAME, 1.0));
        assertThat(matches.unmatched()).containsEntry("Dune Messiah - Frank Herbert.epub", Reason.ALREADY_LINKED);
    }

    @Test
    void anotherCopyDoesNotGoToTheNextBestBook() {
        // On its title alone "Dune" is 0.93 like "Dune Messiah".
        MoonMatches matches = match(List.of(moon("Dune.epub", MONDAY), moon("Dune - Frank Herbert.epub", TUESDAY)),
                file(1, "Dune.epub", "Dune", "Frank Herbert"),
                file(2, "Dune Messiah.epub", "Dune Messiah", "Frank Herbert"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, FILE_NAME, 1.0));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune - Frank Herbert.epub", Reason.ALREADY_LINKED));
    }

    @Test
    void anotherCopyDoesNotGoToTheNextBestBookInALaterRunEither() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune - Frank Herbert.epub", TUESDAY), moon("Dune - Frank Herbert_2.epub", MONDAY)),
                List.of(file(1, "herbert-1.epub", "Dune", "Frank Herbert"),
                        file(2, "herbert-2.epub", "Dune Messiah", "Frank Herbert")),
                List.of(new MoonMatch("Dune - Frank Herbert.epub", 1, TITLE_AUTHOR, 1.0)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune - Frank Herbert_2.epub", Reason.ALREADY_LINKED));
    }

    @Test
    void aNewerCopyTakesOverAKnownMatch() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub", "Dune", null)),
                List.of(new MoonMatch("Dune.epub", 1, FILE_NAME, 1.0)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, FILE_NAME, 1.0));
        assertThat(matches.unmatched()).containsEntry("Dune.epub", Reason.OLDER_COPY);
    }

    @Test
    void anOlderCopyDoesNotTakeOverAKnownMatch() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", TUESDAY), moon("Dune_230.epub", MONDAY)),
                List.of(file(1, "Dune.epub", "Dune", null)),
                List.of(new MoonMatch("Dune.epub", 1, FILE_NAME, 1.0)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OLDER_COPY));
    }

    @Test
    void aTitleNeverTakesOverAKnownMatch() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune - Frank Herbert.epub", TUESDAY)),
                List.of(file(1, "Dune.epub", "Dune", "Frank Herbert")),
                List.of(new MoonMatch("Dune.epub", 1, FILE_NAME, 1.0)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsEntry("Dune - Frank Herbert.epub", Reason.ALREADY_LINKED);
    }

    @Test
    void aMatchWhoseMoonFileIsGoneGoesToTheNextFileThatMatches() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune - Frank Herbert.epub", MONDAY)),
                List.of(file(1, "herbert-1.epub", "Dune", "Frank Herbert")),
                List.of(new MoonMatch("dune old name.epub", 1, FILE_NAME, 1.0)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune - Frank Herbert.epub", 1, TITLE_AUTHOR, 1.0));
    }

    // --- books the linked user can't open

    @Test
    void aVolumeTheUserCannotOpenIsNotTakenForACopyOfAnother() {
        List<GrimmoryBookFile> files = List.of(file(1, "Naruto.epub", null, null), hidden(file(2, "Naruto_2.epub", null, null)));
        List<MoonBookFile> moonBooks = List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY));
        MoonMatch first = new MoonMatch("Naruto.epub", 1, FILE_NAME, 1.0);

        MoonMatches firstRun = MoonBookMatcher.match(moonBooks, files, List.of());
        MoonMatches laterRun = MoonBookMatcher.match(moonBooks, files, List.of(first));

        assertThat(firstRun.found()).containsExactly(first);
        assertThat(laterRun.found()).isEmpty();
        assertThat(firstRun.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.NO_ACCESS));
        assertThat(laterRun.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.NO_ACCESS));
    }

    @Test
    void aBookTheUserCannotOpenDoesNotGoToTheNextBestOne() {
        MoonMatches matches = match(List.of(moon("Dune - Frank Herbert.epub")),
                hidden(file(1, "herbert-1.epub", "Dune", "Frank Herbert")),
                file(2, "herbert-2.epub", "Dune Messiah", "Frank Herbert"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune - Frank Herbert.epub", Reason.NO_ACCESS));
    }

    @Test
    void aBookTheUserCannotOpenThatIsMoreAlikeKeepsItsMoonBook() {
        // Both are found by the same strategy; the one the user can open is less alike.
        MoonBookFile book = moon("The Hitchhikers Guide to the Galaxy.epub");
        GrimmoryBookFile closer = file(1, "a.epub", "The Hitchhikers Guide to the Galaxys", null);
        GrimmoryBookFile further = file(2, "b.epub", "The Hitchhikers Guide to a Galaxy", null);

        assertThat(match(List.of(book), further).found()).hasSize(1);
        assertThat(match(List.of(book), hidden(closer), further).unmatched()).containsExactly(Map.entry(book.name(), Reason.NO_ACCESS));
        assertThat(match(List.of(book), closer, hidden(further)).found()).extracting(MoonMatch::bookFileId).containsExactly(1L);
    }

    @Test
    void ofTheSameBookInTwoLibrariesTheUsersOwnIsMatched() {
        MoonMatches matches = match(List.of(moon("Dune.epub")),
                hidden(file(1, "Dune.epub", "Dune", null)), file(2, "Dune.epub", "Dune", null));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 2, FILE_NAME, 1.0));
    }

    // --- Moon+'s folder

    @Test
    void aBookIsItsPositionAndItsNotes() {
        assertThat(MoonBookFile.of(List.of(
                new MoonFile("Dune.epub.an", MONDAY, "a"),
                new MoonFile("Dune.epub.po", TUESDAY, "b"),
                new MoonFile("Notes only.epub.an", MONDAY, "c"),
                new MoonFile("books.sync", MONDAY, "d"),
                new MoonFile(".po", MONDAY, "e"))))
                .containsExactly(
                        new MoonBookFile("Dune.epub", TUESDAY, MONDAY),
                        new MoonBookFile("Notes only.epub", null, MONDAY));
    }

    private static MoonMatches match(List<MoonBookFile> moonBooks, GrimmoryBookFile... files) {
        return MoonBookMatcher.match(moonBooks, List.of(files), List.of());
    }

    private static MoonBookFile moon(String name) {
        return moon(name, MONDAY);
    }

    private static MoonBookFile moon(String name, Instant positionModifiedAt) {
        return new MoonBookFile(name, positionModifiedAt, null);
    }

    /** Each file in a book of its own. */
    private static GrimmoryBookFile file(long id, String fileName, String title, String author) {
        return new GrimmoryBookFile(id, id, true, true, new BookIdentity(fileName, title, author, null));
    }

    private static GrimmoryBookFile hidden(GrimmoryBookFile file) {
        return new GrimmoryBookFile(file.bookFileId(), file.bookId(), file.primary(), false, file.identity());
    }
}
