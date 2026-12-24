package org.booklore.service.moonsync.matching;

import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.MoonFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MoonBookMatcherTest {

    private static final Instant MONDAY = Instant.parse("2026-12-21T20:00:00Z");
    private static final Instant TUESDAY = Instant.parse("2026-12-22T20:00:00Z");

    // --- the name

    @Test
    void theSameNameIsTheSameBook() {
        MoonMatches matches = match(List.of(moon("Network Troubleshooting Tools - Joseph D Sloan.epub")),
                file(1, "Network Troubleshooting Tools - Joseph D Sloan.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Network Troubleshooting Tools - Joseph D Sloan.epub", 1, false));
        assertThat(matches.unmatched()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(ignoreLeadingAndTrailingWhitespace = false, value = {
            "Dune Messiah.epub,Dune.epub",
            "Dune - Frank Herbert.epub,Dune.epub",
            "dune.epub,Dune.epub",
            "Dune.EPUB,Dune.epub",
            "Pride  Prejudice.epub,Pride Prejudice.epub",
            "Dune .epub,Dune.epub",
            "Café.epub,Cafe.epub",
            // Another format is another file.
            "Dune.mobi,Dune.epub",
    })
    void anyOtherNameIsAnotherBook(String moonFileName, String fileName) {
        MoonMatches matches = match(List.of(moon(moonFileName)), file(1, fileName));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry(moonFileName, Reason.NO_CANDIDATE));
    }

    @Test
    void theFormatPicksTheFileWithinTheBook() {
        GrimmoryBookFile pdf = new GrimmoryBookFile(1, 7, true, true, "Dune.pdf");
        GrimmoryBookFile epub = new GrimmoryBookFile(2, 7, false, true, "Dune.epub");

        assertThat(match(List.of(moon("Dune.epub"), moon("Dune.pdf")), pdf, epub).found())
                .containsExactlyInAnyOrder(new MoonMatch("Dune.epub", 2, false), new MoonMatch("Dune.pdf", 1, false));
    }

    @Test
    void twoBooksWithOneNameAreNotGuessedBetween() {
        MoonMatches matches = match(List.of(moon("Dune.epub")), file(1, "Dune.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.AMBIGUOUS));
    }

    @Test
    void ofTwoFilesOfOneBookWithOneNameThePrimaryOneStandsForTheBook() {
        GrimmoryBookFile first = new GrimmoryBookFile(1, 7, false, true, "Dune.epub");
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, "Dune.epub");
        GrimmoryBookFile last = new GrimmoryBookFile(3, 7, false, true, "Dune.epub");

        assertThat(match(List.of(moon("Dune.epub")), first, primary, last).found()).containsExactly(new MoonMatch("Dune.epub", 2, false));
        assertThat(match(List.of(moon("Dune.epub")), last, first).found()).containsExactly(new MoonMatch("Dune.epub", 1, false));
    }

    // --- the number

    @ParameterizedTest
    @CsvSource({
            "Dune_2.epub, Dune.epub",
            "1984 - George Orwell_107.epub, 1984 - George Orwell.epub",
            "Dune v1.5_230.epub, Dune v1.5.epub",
            // Only the last one.
            "Dune_1_230.epub, Dune_1.epub",
    })
    void aNumberAtTheEndOfThePhonesNameIsIgnored(String moonFileName, String fileName) {
        assertThat(match(List.of(moon(moonFileName)), file(1, fileName)).found()).containsExactly(new MoonMatch(moonFileName, 1, true));
    }

    @ParameterizedTest
    @CsvSource({
            "Dune 2.epub, Dune.epub",
            "Dune2.epub, Dune.epub",
            "Dune_2b.epub, Dune.epub",
            "Dune_.epub, Dune.epub",
            "Dune_2 Messiah.epub, Dune Messiah.epub",
            "Dune_1_230.epub, Dune.epub",
            "dune_230.epub, Dune.epub",
            // It is the phone's file that carries one, not Grimmory's.
            "Dune.epub, Dune_230.epub",
            "Dune_12.epub, Dune_230.epub",
    })
    void nothingElseIsTakenForThatNumber(String moonFileName, String fileName) {
        assertThat(match(List.of(moon(moonFileName)), file(1, fileName)).unmatched())
                .containsExactly(Map.entry(moonFileName, Reason.NO_CANDIDATE));
    }

    @Test
    void aFileWithTheSameNumberComesFirst() {
        MoonMatches matches = match(List.of(moon("Naruto_2.epub")), file(1, "Naruto.epub"), file(2, "Naruto_2.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto_2.epub", 2, false));
    }

    // --- two Moon+ files for one book file

    @Test
    void theExactNameWinsOverACopyReadLater() {
        MoonMatches matches = match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)), file(1, "Naruto.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto.epub", 1, false));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Naruto_2.epub", 1L));
    }

    @Test
    void theExactNameWinsEvenWithoutAPosition() {
        MoonMatches matches = match(
                List.of(new MoonBookFile("Dune.epub", null, MONDAY), moon("Dune_230.epub", TUESDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, false));
    }

    @Test
    void ofTwoCopiesTheOneReadLastWins() {
        MoonMatches matches = match(List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, true));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_12.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune_12.epub", 1L));
    }

    @Test
    void aCopyWithoutAPositionLosesToOneThatHasIt() {
        MoonMatches matches = match(
                List.of(new MoonBookFile("Dune_12.epub", null, TUESDAY), moon("Dune_230.epub", MONDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, true));
    }

    // --- matches of earlier runs

    @Test
    void aKnownMatchStaysWhateverTheFileIsCalledNow() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune.epub")),
                List.of(file(1, "Renamed.epub"), file(2, "Dune.epub")), List.of(new MoonMatch("Dune.epub", 1, false)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).isEmpty();
        assertThat(matches.undone()).isEmpty();
    }

    @Test
    void aFileWithTheNumberThatCameLaterTakesTheMoonBookOver() {
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, true);

        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, "Naruto.epub"), file(2, "Naruto_2.epub")), List.of(wrong));

        assertThat(matches.undone()).containsExactly(wrong);
        assertThat(matches.found()).containsExactlyInAnyOrder(new MoonMatch("Naruto.epub", 1, false), new MoonMatch("Naruto_2.epub", 2, false));
        assertThat(matches.unmatched()).isEmpty();
    }

    @Test
    void aWrongMatchIsUndoneAlsoWhenTheUserCannotOpenTheRightFile() {
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, true);

        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto_2.epub")),
                List.of(file(1, "Naruto.epub"), hidden(file(2, "Naruto_2.epub"))), List.of(wrong));

        assertThat(matches.undone()).containsExactly(wrong);
        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.NO_ACCESS));
    }

    @ParameterizedTest
    @CsvSource({
            // By the exact name, whatever the files are called by now.
            "false, Dune.epub, Dune_230.epub",
            "false, Renamed.epub, Dune_230.epub",
            // Nothing else has the number.
            "true, Dune.epub, Other_230.epub",
            "true, Renamed.epub, Other_230.epub",
            // The linked file itself has it by now.
            "true, Dune_230.epub, Other.epub",
    })
    void aMatchIsNotUndoneOtherwise(boolean numberIgnored, String linkedFile, String otherFile) {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune_230.epub")), List.of(file(1, linkedFile), file(2, otherFile)),
                List.of(new MoonMatch("Dune_230.epub", 1, numberIgnored)));

        assertThat(matches.undone()).isEmpty();
        assertThat(matches.found()).isEmpty();
    }

    @Test
    void aWrongMatchIsUndoneAlsoWhenItsFileWasRenamed() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto_2.epub")),
                List.of(file(1, "Naruto 1.epub"), file(2, "Naruto_2.epub")), List.of(new MoonMatch("Naruto_2.epub", 1, true)));

        assertThat(matches.undone()).containsExactly(new MoonMatch("Naruto_2.epub", 1, true));
        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto_2.epub", 2, false));
    }

    @Test
    void aMatchByTheExactNameStaysWhenItsFileGetsTheNameOfAnotherMoonBook() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_1.epub", MONDAY), moon("Dune.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_1.epub", 1, false)));

        assertThat(matches.undone()).isEmpty();
        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.OTHER_COPY));
    }

    @Test
    void aLinkedBookStillCountsWhenANameIsAmbiguous() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub"), file(2, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, true)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.AMBIGUOUS));
        assertThat(matches.otherCopies()).isEmpty();
    }

    @Test
    void theExactNameTakesOverTheKnownMatchOfACopyWhoseFileWasRenamed() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Renamed.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Renamed.epub")), List.of(new MoonMatch("Dune_230.epub", 1, true)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Renamed.epub", 1, false));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aNewerCopyDoesNotTakeOverAMatchWhoseFileHasExactlyThatNameByNow() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_2.epub", MONDAY), moon("Dune_2_3.epub", TUESDAY)),
                List.of(file(1, "Dune_2.epub")), List.of(new MoonMatch("Dune_2.epub", 1, true)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.undone()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_2_3.epub", Reason.OTHER_COPY));
    }

    @ParameterizedTest
    @CsvSource({
            // Its file, another file of the same name, and one that Grimmory renamed.
            "Naruto.epub, Emma.epub",
            "Naruto.epub, Naruto.epub",
            "Naruto v1.epub, Emma.epub",
    })
    void aMatchThatIgnoredTheNumberIsUndoneOnceThePhoneHasTheFileWithoutIt(String linkedFile, String otherFile) {
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, true);

        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, linkedFile), file(2, otherFile)), List.of(wrong));

        assertThat(matches.undone()).containsExactly(wrong);
        assertThat(matches.found()).extracting(MoonMatch::moonFileName).doesNotContain("Naruto_2.epub");
    }

    @Test
    void aNumberedFileIsNoCopyWhenThePhoneHasTheOtherOneLinkedElsewhere() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, "Renamed.epub"), file(2, "Naruto.epub")), List.of(new MoonMatch("Naruto.epub", 1, false)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).as("nothing is linked to the file it would be a copy of").isEmpty();
    }

    @Test
    void theExactNameTakesOverTheKnownMatchOfACopyReadLater() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_230.epub", 1, true)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, false));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aCopyReadLaterDoesNotTakeOverTheKnownMatchOfTheExactName() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune.epub", 1, false)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aNewerCopyTakesOverTheKnownMatchOfAnother() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, true)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, true));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_12.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune_12.epub", 1L));
    }

    @Test
    void anOlderCopyDoesNotTakeOverTheKnownMatchOfAnother() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", TUESDAY), moon("Dune_230.epub", MONDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, true)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aMatchWhoseMoonFileIsGoneGoesToTheNextFileThatMatches() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune.epub")),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("old name.epub", 1, false)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, false));
        assertThat(matches.unmatched()).isEmpty();
    }

    // --- books the linked user can't open

    @Test
    void aVolumeTheUserCannotOpenIsNotTakenForACopyOfAnother() {
        List<GrimmoryBookFile> files = List.of(file(1, "Naruto.epub"), hidden(file(2, "Naruto_2.epub")));
        List<MoonBookFile> moonBooks = List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY));
        MoonMatch first = new MoonMatch("Naruto.epub", 1, false);

        MoonMatches firstRun = MoonBookMatcher.match(moonBooks, files, List.of());
        MoonMatches laterRun = MoonBookMatcher.match(moonBooks, files, List.of(first));

        assertThat(firstRun.found()).containsExactly(first);
        assertThat(laterRun.found()).isEmpty();
        assertThat(firstRun.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.NO_ACCESS));
        assertThat(laterRun.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.NO_ACCESS));
    }

    @Test
    void ofTheSameBookInTwoLibrariesTheUsersOwnIsMatched() {
        MoonMatches matches = match(List.of(moon("Dune.epub")), hidden(file(1, "Dune.epub")), file(2, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 2, false));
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
    private static GrimmoryBookFile file(long id, String fileName) {
        return new GrimmoryBookFile(id, id, true, true, fileName);
    }

    private static GrimmoryBookFile hidden(GrimmoryBookFile file) {
        return new GrimmoryBookFile(file.bookFileId(), file.bookId(), file.primary(), false, file.fileName());
    }
}
