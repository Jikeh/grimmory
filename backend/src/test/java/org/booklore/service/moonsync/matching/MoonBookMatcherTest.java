package org.booklore.service.moonsync.matching;

import org.booklore.model.enums.MoonNameMatch;
import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.MoonFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MoonBookMatcherTest {

    private static final Instant MONDAY = Instant.parse("2026-12-21T20:00:00Z");
    private static final Instant TUESDAY = Instant.parse("2026-12-22T20:00:00Z");

    // --- the name

    @Test
    void theSameNameIsTheSameBook() {
        MoonMatches matches = match(List.of(moon("Network Troubleshooting Tools - Joseph D Sloan.epub")),
                file(1, "Network Troubleshooting Tools - Joseph D Sloan.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Network Troubleshooting Tools - Joseph D Sloan.epub", 1, MoonNameMatch.EXACT));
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
        GrimmoryBookFile pdf = new GrimmoryBookFile(1, 7, true, true, "Dune.pdf", Set.of(), null);
        GrimmoryBookFile epub = new GrimmoryBookFile(2, 7, false, true, "Dune.epub", Set.of(), null);

        assertThat(match(List.of(moon("Dune.epub"), moon("Dune.pdf")), pdf, epub).found())
                .containsExactlyInAnyOrder(new MoonMatch("Dune.epub", 2, MoonNameMatch.EXACT), new MoonMatch("Dune.pdf", 1, MoonNameMatch.EXACT));
    }

    @Test
    void twoBooksWithOneNameAreNotGuessedBetween() {
        MoonMatches matches = match(List.of(moon("Dune.epub")), file(1, "Dune.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.AMBIGUOUS));
    }

    @Test
    void ofTwoFilesOfOneBookWithOneNameThePrimaryOneStandsForTheBook() {
        GrimmoryBookFile first = new GrimmoryBookFile(1, 7, false, true, "Dune.epub", Set.of(), null);
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, "Dune.epub", Set.of(), null);
        GrimmoryBookFile last = new GrimmoryBookFile(3, 7, false, true, "Dune.epub", Set.of(), null);

        assertThat(match(List.of(moon("Dune.epub")), first, primary, last).found()).containsExactly(new MoonMatch("Dune.epub", 2, MoonNameMatch.EXACT));
        assertThat(match(List.of(moon("Dune.epub")), last, first).found()).containsExactly(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT));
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
        assertThat(match(List.of(moon(moonFileName)), file(1, fileName)).found()).containsExactly(new MoonMatch(moonFileName, 1, MoonNameMatch.NUMBER_IGNORED));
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

        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto_2.epub", 2, MoonNameMatch.EXACT));
    }

    // --- two Moon+ files for one book file

    @Test
    void theExactNameWinsOverACopyReadLater() {
        MoonMatches matches = match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)), file(1, "Naruto.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto.epub", 1, MoonNameMatch.EXACT));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Naruto_2.epub", 1L));
    }

    @Test
    void theExactNameWinsEvenWithoutAPosition() {
        MoonMatches matches = match(
                List.of(new MoonBookFile("Dune.epub", null, MONDAY, null), moon("Dune_230.epub", TUESDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT));
    }

    @Test
    void ofTwoCopiesTheOneReadLastWins() {
        MoonMatches matches = match(List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, MoonNameMatch.NUMBER_IGNORED));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_12.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune_12.epub", 1L));
    }

    @Test
    void aCopyWithoutAPositionLosesToOneThatHasIt() {
        MoonMatches matches = match(
                List.of(new MoonBookFile("Dune_12.epub", null, TUESDAY, null), moon("Dune_230.epub", MONDAY)), file(1, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, MoonNameMatch.NUMBER_IGNORED));
    }

    // --- matches of earlier runs

    @Test
    void aKnownMatchStaysWhateverTheFileIsCalledNow() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune.epub")),
                List.of(file(1, "Renamed.epub"), file(2, "Dune.epub")), List.of(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).isEmpty();
        assertThat(matches.undone()).isEmpty();
    }

    @Test
    void aFileWithTheNumberThatCameLaterTakesTheMoonBookOver() {
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, MoonNameMatch.NUMBER_IGNORED);

        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, "Naruto.epub"), file(2, "Naruto_2.epub")), List.of(wrong));

        assertThat(matches.undone()).containsExactly(wrong);
        assertThat(matches.found()).containsExactlyInAnyOrder(new MoonMatch("Naruto.epub", 1, MoonNameMatch.EXACT), new MoonMatch("Naruto_2.epub", 2, MoonNameMatch.EXACT));
        assertThat(matches.unmatched()).isEmpty();
    }

    @Test
    void aWrongMatchIsUndoneAlsoWhenTheUserCannotOpenTheRightFile() {
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, MoonNameMatch.NUMBER_IGNORED);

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
                List.of(new MoonMatch("Dune_230.epub", 1, numberIgnored ? MoonNameMatch.NUMBER_IGNORED : MoonNameMatch.EXACT)));

        assertThat(matches.undone()).isEmpty();
        assertThat(matches.found()).isEmpty();
    }

    @Test
    void aWrongMatchIsUndoneAlsoWhenItsFileWasRenamed() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto_2.epub")),
                List.of(file(1, "Naruto 1.epub"), file(2, "Naruto_2.epub")), List.of(new MoonMatch("Naruto_2.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.undone()).containsExactly(new MoonMatch("Naruto_2.epub", 1, MoonNameMatch.NUMBER_IGNORED));
        assertThat(matches.found()).containsExactly(new MoonMatch("Naruto_2.epub", 2, MoonNameMatch.EXACT));
    }

    @Test
    void aMatchByTheExactNameStaysWhenItsFileGetsTheNameOfAnotherMoonBook() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_1.epub", MONDAY), moon("Dune.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_1.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.undone()).isEmpty();
        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.OTHER_COPY));
    }

    @Test
    void aLinkedBookStillCountsWhenANameIsAmbiguous() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub"), file(2, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.AMBIGUOUS));
        assertThat(matches.otherCopies()).isEmpty();
    }

    @Test
    void theExactNameTakesOverTheKnownMatchOfACopyWhoseFileWasRenamed() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Renamed.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Renamed.epub")), List.of(new MoonMatch("Dune_230.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Renamed.epub", 1, MoonNameMatch.EXACT));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aNewerCopyDoesNotTakeOverAMatchWhoseFileHasExactlyThatNameByNow() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_2.epub", MONDAY), moon("Dune_2_3.epub", TUESDAY)),
                List.of(file(1, "Dune_2.epub")), List.of(new MoonMatch("Dune_2.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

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
        MoonMatch wrong = new MoonMatch("Naruto_2.epub", 1, MoonNameMatch.NUMBER_IGNORED);

        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, linkedFile), file(2, otherFile)), List.of(wrong));

        assertThat(matches.undone()).containsExactly(wrong);
        assertThat(matches.found()).extracting(MoonMatch::moonFileName).doesNotContain("Naruto_2.epub");
    }

    @Test
    void aNumberedFileIsNoCopyWhenThePhoneHasTheOtherOneLinkedElsewhere() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY)),
                List.of(file(1, "Renamed.epub"), file(2, "Naruto.epub")), List.of(new MoonMatch("Naruto.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Naruto_2.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).as("nothing is linked to the file it would be a copy of").isEmpty();
    }

    @Test
    void theExactNameTakesOverTheKnownMatchOfACopyReadLater() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_230.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aCopyReadLaterDoesNotTakeOverTheKnownMatchOfTheExactName() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aNewerCopyTakesOverTheKnownMatchOfAnother() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", MONDAY), moon("Dune_230.epub", TUESDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune_230.epub", 1, MoonNameMatch.NUMBER_IGNORED));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_12.epub", Reason.OTHER_COPY));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune_12.epub", 1L));
    }

    @Test
    void anOlderCopyDoesNotTakeOverTheKnownMatchOfAnother() {
        MoonMatches matches = MoonBookMatcher.match(
                List.of(moon("Dune_12.epub", TUESDAY), moon("Dune_230.epub", MONDAY)),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("Dune_12.epub", 1, MoonNameMatch.NUMBER_IGNORED)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune_230.epub", Reason.OTHER_COPY));
    }

    @Test
    void aMatchWhoseMoonFileIsGoneGoesToTheNextFileThatMatches() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune.epub")),
                List.of(file(1, "Dune.epub")), List.of(new MoonMatch("old name.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT));
        assertThat(matches.unmatched()).isEmpty();
    }

    // --- books the linked user can't open

    @Test
    void aVolumeTheUserCannotOpenIsNotTakenForACopyOfAnother() {
        List<GrimmoryBookFile> files = List.of(file(1, "Naruto.epub"), hidden(file(2, "Naruto_2.epub")));
        List<MoonBookFile> moonBooks = List.of(moon("Naruto.epub", MONDAY), moon("Naruto_2.epub", TUESDAY));
        MoonMatch first = new MoonMatch("Naruto.epub", 1, MoonNameMatch.EXACT);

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

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune.epub", 2, MoonNameMatch.EXACT));
    }

    // --- the name that Moon+ gives a download

    /** Seen on a phone: Grimmory's file has the year, too. */
    @Test
    void aDownloadIsKnownByItsTitleAndAuthor() {
        MoonMatches matches = match(List.of(moon("The Man in the High Castle - Philip K. Dick.epub")),
                file(1, "The Man in the High Castle - Philip K. Dick (1992).epub", "The Man in the High Castle - Philip K. Dick.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("The Man in the High Castle - Philip K. Dick.epub", 1, MoonNameMatch.DOWNLOAD));
    }

    @Test
    void aLongDownloadIsKnownByItsBeginning() {
        String beginning = "x".repeat(100);

        MoonMatches matches = match(List.of(moon(beginning + "42.epub")), file(1, "x.epub", beginning + ".epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch(beginning + "42.epub", 1, MoonNameMatch.DOWNLOAD));
    }

    @Test
    void aFileOfExactlyThatNameComesBeforeTheOneThatWouldGetItAsADownload() {
        MoonMatches matches = match(List.of(moon("Dune - Frank Herbert.epub")),
                file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub"), file(2, "Dune - Frank Herbert.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune - Frank Herbert.epub", 2, MoonNameMatch.EXACT));
    }

    /** As two editions, or titles that only differ in special characters. */
    @Test
    void aDownloadThatCanBeOfSeveralBooksIsOfNone() {
        MoonMatches matches = match(List.of(moon("Dune - Frank Herbert.epub")),
                file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub"), file(2, "Dune (1992).epub", "Dune - Frank Herbert.epub"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune - Frank Herbert.epub", Reason.AMBIGUOUS));
    }

    @Test
    void ofSeveralFilesOfOneBookADownloadIsThePrimaryOne() {
        GrimmoryBookFile other = new GrimmoryBookFile(1, 7, false, true, "Dune (scan).epub", Set.of("Dune - Frank Herbert.epub"), null);
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, "Dune (1965).epub", Set.of("Dune - Frank Herbert.epub"), null);

        assertThat(match(List.of(moon("Dune - Frank Herbert.epub")), other, primary).found()).extracting(MoonMatch::bookFileId).containsExactly(2L);
    }

    @Test
    void ofSeveralFilesOfOneBookADownloadIsTheOneThatWasDownloaded() {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile downloaded = new GrimmoryBookFile(1, 7, false, true, "Dune (scan).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));
        GrimmoryBookFile primary = new GrimmoryBookFile(2, 7, true, true, "Dune (1965).epub", Set.of(download), null);

        assertThat(match(List.of(moon(download)), downloaded, primary).found()).extracting(MoonMatch::bookFileId).containsExactly(1L);
    }

    /** Moon+ gave the 1992 one the name that the other has here. The user decided on 2026-12-28 that the exact name wins all the same. */
    @ParameterizedTest
    @ValueSource(longs = {7, 8})
    void aFileOfExactlyTheNameIsTakenAlsoWhenAnotherOneWasDownloadedUnderIt(long bookOfTheOther) {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile exact = new GrimmoryBookFile(1, 7, false, true, download, Set.of(download), null);
        GrimmoryBookFile downloaded = new GrimmoryBookFile(2, bookOfTheOther, true, true, "Dune - Frank Herbert (1992).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));

        assertThat(match(List.of(moon(download)), exact, downloaded).found()).containsExactly(new MoonMatch(download, 1, MoonNameMatch.EXACT));
    }

    @Test
    void aDownloadIsLinkedAlsoWhenAFileThatTheUserCannotOpenHasTheName() {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile downloaded = new GrimmoryBookFile(2, 2, true, true, "Dune (1965).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));

        assertThat(match(List.of(moon(download)), hidden(file(1, download)), downloaded).found())
                .containsExactly(new MoonMatch(download, 2, MoonNameMatch.DOWNLOAD));
    }

    @Test
    void ofTwoEditionsTheOneThatWasDownloadedIsLinked() {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile downloaded = new GrimmoryBookFile(2, 2, true, true, "Dune (1992).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));
        GrimmoryBookFile alsoDownloaded = new GrimmoryBookFile(3, 3, true, true, "Dune (2005).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));

        assertThat(match(List.of(moon(download)), file(1, "Dune (1965).epub", download), downloaded).found()).extracting(MoonMatch::bookFileId).containsExactly(2L);
        assertThat(match(List.of(moon(download)), downloaded, alsoDownloaded).unmatched()).containsExactly(Map.entry(download, Reason.AMBIGUOUS));
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void whenThePhoneHasBothTheExactNameWinsWhicheverWasReadLast(boolean downloadIsNewer) {
        MoonMatches matches = match(List.of(moon("Dune - Frank Herbert.epub", downloadIsNewer ? TUESDAY : MONDAY),
                moon("Dune (1965).epub", downloadIsNewer ? MONDAY : TUESDAY)), file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub"));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune (1965).epub", 1, MoonNameMatch.EXACT));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune - Frank Herbert.epub", 1L));
    }

    @ParameterizedTest
    @CsvSource({
            // A match, and the file that comes later: whether it takes over.
            "DOWNLOAD, Dune (1965).epub, true",
            "NUMBER_IGNORED, Dune - Frank Herbert.epub, true",
            "EXACT, Dune - Frank Herbert.epub, false",
            "DOWNLOAD, Dune (1965)_2.epub, false",
    })
    void aKnownMatchGivesWayToABetterNameOnly(MoonNameMatch by, String later, boolean takesOver) {
        String linked = switch (by) {
            case EXACT -> "Dune (1965).epub";
            case DOWNLOAD -> "Dune - Frank Herbert.epub";
            case NUMBER_IGNORED -> "Dune (1965)_7.epub";
        };

        MoonMatches matches = MoonBookMatcher.match(List.of(moon(linked, MONDAY), moon(later, TUESDAY)),
                List.of(file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub")), List.of(new MoonMatch(linked, 1, by)));

        assertThat(matches.found()).extracting(MoonMatch::moonFileName).isEqualTo(takesOver ? List.of(later) : List.of());
        assertThat(matches.unmatched()).containsExactly(Map.entry(takesOver ? linked : later, Reason.OTHER_COPY));
        assertThat(matches.undone()).isEmpty();
    }

    /** The phone's last copy of the book is the one that is read, whatever an older one is called. */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void whatMoonDownloadedLastComesBeforeTheExactName(boolean isOldCopyLinked) {
        GrimmoryBookFile downloaded = downloaded(file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub"));
        List<MoonMatch> known = isOldCopyLinked ? List.of(new MoonMatch("Dune (1965).epub", 1, MoonNameMatch.EXACT)) : List.of();

        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune (1965).epub", TUESDAY), moon("Dune - Frank Herbert.epub", MONDAY)), List.of(downloaded), known);

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune - Frank Herbert.epub", 1, MoonNameMatch.DOWNLOAD));
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune (1965).epub", 1L));
    }

    /** Also while only Grimmory has written its file: the phone has the download. */
    @ParameterizedTest
    @CsvSource({"true", "false"})
    void aMatchOfTheLastDownloadStaysWhenAnOlderCopyIsRead(boolean isMadeHere) {
        String download = "Dune - Frank Herbert.epub";
        MoonMatches matches = MoonBookMatcher.match(List.of(isMadeHere ? madeHere(download, MONDAY) : moon(download, MONDAY), moon("Dune (1965).epub", TUESDAY)),
                List.of(downloaded(file(1, "Dune (1965).epub", download))), List.of(new MoonMatch(download, 1, MoonNameMatch.DOWNLOAD)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune (1965).epub", Reason.OTHER_COPY));
    }

    /** It can have been cancelled, or be gone from the phone, unless Moon+ has written something for it. */
    @ParameterizedTest
    @CsvSource({"true, true, true", "true, false, false", "false, true, false"})
    void aMatchOfADownloadFromLongAgoStaysUntilAnotherCopyIsRead(boolean isMadeHere, boolean isReadSince, boolean goesToTheOther) {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile file = new GrimmoryBookFile(1, 1, true, true, "Dune (1965).epub", Set.of(download), new MoonDownload(download, MONDAY, false, null));
        MoonMatches matches = MoonBookMatcher.match(List.of(isMadeHere ? madeHere(download, MONDAY) : moon(download, MONDAY), moon("Dune (1965).epub", isReadSince ? TUESDAY : MONDAY)),
                List.of(file), List.of(new MoonMatch(download, 1, MoonNameMatch.DOWNLOAD)));

        assertThat(matches.found()).isEqualTo(goesToTheOther ? List.of(new MoonMatch("Dune (1965).epub", 1, MoonNameMatch.EXACT)) : List.of());
    }

    /** Title and authors can be edited after the download. */
    @Test
    void aMatchOfADownloadStaysWhenItWouldHaveAnotherNameNow() {
        MoonMatches matches = MoonBookMatcher.match(List.of(moon("Dune - Frank Herbert.epub")),
                List.of(file(1, "Dune (1965).epub", "Dune 1 - Frank Herbert.epub"), file(2, "Dune - Frank Herbert.epub")),
                List.of(new MoonMatch("Dune - Frank Herbert.epub", 1, MoonNameMatch.DOWNLOAD)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.undone()).isEmpty();
    }

    /** They have random numbers, so the phone has both. */
    @Test
    void aMatchOfALongDownloadStaysWhenAnotherOneIsDownloaded() {
        String beginning = "x".repeat(100);
        GrimmoryBookFile before = file(1, "one.epub", beginning + ".epub");
        GrimmoryBookFile since = new GrimmoryBookFile(2, 2, true, true, "two.epub", Set.of(beginning + ".epub"), new MoonDownload(beginning + ".epub", MONDAY, true, null));
        MoonMatch linked = new MoonMatch(beginning + "42.epub", 1, MoonNameMatch.DOWNLOAD);

        MoonMatches later = MoonBookMatcher.match(List.of(moon(beginning + "42.epub")), List.of(before, since), List.of(linked));
        MoonMatches first = match(List.of(moon(beginning + "42.epub")), before, since);

        assertThat(later.undone()).isEmpty();
        assertThat(later.found()).isEmpty();
        assertThat(first.unmatched()).containsExactly(Map.entry(beginning + "42.epub", Reason.AMBIGUOUS));
    }

    /** Moon+ writes over a file of the same name: 10.8's {@code BookDownloadService.createDownloadFinishNotification}, {@code T.renameFile}. */
    @Test
    void aMatchOfADownloadGoesToTheEditionThatWasDownloadedSince() {
        String download = "Dune - Frank Herbert.epub";
        GrimmoryBookFile before = file(1, "Dune (1965).epub", download);
        GrimmoryBookFile since = new GrimmoryBookFile(2, 2, true, true, "Dune (1992).epub", Set.of(download), new MoonDownload(download, MONDAY, true, null));
        MoonMatch linked = new MoonMatch(download, 1, MoonNameMatch.DOWNLOAD);

        MoonMatches matches = MoonBookMatcher.match(List.of(moon(download)), List.of(before, since), List.of(linked));

        assertThat(matches.undone()).containsExactly(linked);
        assertThat(matches.found()).containsExactly(new MoonMatch(download, 2, MoonNameMatch.DOWNLOAD));
    }

    @Test
    void aDownloadsNameIsUnforeseenWhenItIsCutOrAnothersToo() {
        String shared = "Dune - Frank Herbert.epub";
        GrimmoryBookFile downloaded = new GrimmoryBookFile(1, 1, true, true, "Dune (1965).epub", Set.of(shared), new MoonDownload(shared, MONDAY, true, null));
        GrimmoryBookFile longOne = file(3, "Long.epub", "x".repeat(100) + ".epub");

        assertThat(match(List.of(moon(shared)), downloaded, file(2, "Dune (1984).epub", shared)).unforeseen()).containsExactly(1L);
        assertThat(match(List.of(moon("x".repeat(100) + "42.epub")), longOne).unforeseen()).containsExactly(3L);
        assertThat(match(List.of(moon(shared)), downloaded).unforeseen()).isEmpty();
        assertThat(match(List.of(moon("Dune (1965).epub")), downloaded).unforeseen()).isEmpty();
    }

    // --- files that Grimmory made

    @ParameterizedTest
    @CsvSource({
            "EXACT, Dune (1965).epub, Dune - Frank Herbert.epub",
            "DOWNLOAD, Dune - Frank Herbert.epub, Dune (1965).epub",
    })
    void aBookStartedUnderOneNameGoesToMoonsOwnFileOfTheOther(MoonNameMatch by, String startedAs, String onPhone) {
        GrimmoryBookFile dune = file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub");
        MoonNameMatch other = by == MoonNameMatch.EXACT ? MoonNameMatch.DOWNLOAD : MoonNameMatch.EXACT;
        List<MoonBookFile> moonBooks = List.of(madeHere(startedAs, TUESDAY), moon(onPhone, MONDAY));

        MoonMatches first = MoonBookMatcher.match(moonBooks, List.of(dune), List.of(new MoonMatch(startedAs, 1, by)));
        MoonMatches later = MoonBookMatcher.match(moonBooks, List.of(dune), List.of(new MoonMatch(onPhone, 1, other)));

        assertThat(first.found()).containsExactly(new MoonMatch(onPhone, 1, other));
        assertThat(later.found()).as("it doesn't go back").isEmpty();
        assertThat(List.of(first, later)).allSatisfy(matches -> {
            assertThat(matches.unmatched()).containsExactly(Map.entry(startedAs, Reason.LEFT_OVER));
            assertThat(matches.otherCopies()).isEmpty();
        });
    }

    /** Then the file has a name that is no book's any more. */
    @Test
    void aFileMadeHereIsLeftOverAlsoWhenItsBookWasRenamed() {
        GrimmoryBookFile dune = file(1, "Dune (1965).epub", "Dune, Book One - Frank Herbert.epub");
        List<MoonBookFile> moonBooks = List.of(madeHere("Dune - Frank Herbert.epub", MONDAY), moon("Dune, Book One - Frank Herbert.epub", TUESDAY));

        MoonMatches matches = MoonBookMatcher.match(moonBooks, List.of(dune), List.of(new MoonMatch("Dune - Frank Herbert.epub", 1, MoonNameMatch.DOWNLOAD)));

        assertThat(matches.found()).containsExactly(new MoonMatch("Dune, Book One - Frank Herbert.epub", 1, MoonNameMatch.DOWNLOAD));
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune - Frank Herbert.epub", Reason.LEFT_OVER));
        assertThat(match(moonBooks, dune).unmatched()).as("later").containsExactly(Map.entry("Dune - Frank Herbert.epub", Reason.LEFT_OVER));
    }

    /** The book it was made for isn't there any more, or never got another. */
    @Test
    void aFileMadeHereWhoseNameIsNoBooksAndWhoseBookHasNoOtherIsUnknown() {
        assertThat(match(List.of(madeHere("Dune.epub", MONDAY)), file(1, "Renamed.epub")).unmatched())
                .containsExactly(Map.entry("Dune.epub", Reason.NO_CANDIDATE));
    }

    @Test
    void aBookStartedHereStaysLinkedWhileThePhoneHasNothing() {
        MoonMatches matches = MoonBookMatcher.match(List.of(madeHere("Dune.epub", MONDAY)), List.of(file(1, "Dune.epub")),
                List.of(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).isEmpty();
    }

    /** As after its file in Grimmory was replaced. */
    @Test
    void aFileMadeHereIsLinkedAgainWhenItsLinkIsGone() {
        assertThat(match(List.of(madeHere("Dune.epub", MONDAY)), file(1, "Dune.epub")).found())
                .containsExactly(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT));
    }

    @Test
    void aNumberedFileIsAnotherVolumeAlsoWhenTheOneWithoutItWasMadeHere() {
        MoonMatches matches = MoonBookMatcher.match(List.of(madeHere("Dune.epub", MONDAY), moon("Dune_230.epub", TUESDAY)), List.of(file(1, "Dune.epub")),
                List.of(new MoonMatch("Dune.epub", 1, MoonNameMatch.EXACT)));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.otherCopies()).containsExactly(Map.entry("Dune_230.epub", 1L));
    }

    /** Its book was started, and is linked elsewhere by now. */
    @Test
    void aFileMadeHereIsNoOtherBooksWhateverThatIsCalled() {
        MoonMatches matches = match(List.of(madeHere("Dune.epub", MONDAY)), file(1, "Renamed.epub"), file(2, "Dune.epub"));

        assertThat(matches.found()).isEmpty();
        assertThat(matches.unmatched()).containsExactly(Map.entry("Dune.epub", Reason.LEFT_OVER));
    }

    // --- whether it is worth looking

    @ParameterizedTest
    @CsvSource({
            "Dune (1965).epub, true",
            "Dune (1965)_12.epub, true",
            "Dune - Frank Herbert.epub, true",
            "Dune.epub, false",
            "Dune (1965).pdf, false",
    })
    void saysWhichNamesABookFileCanHaveOnThePhone(String moonFileName, boolean canBe) {
        assertThat(MoonBookMatcher.canBe(moonFileName, file(1, "Dune (1965).epub", "Dune - Frank Herbert.epub"))).isEqualTo(canBe);
    }

    // --- Moon+'s folder

    @Test
    void aPositionWithNotesOfMoonsIsNotAsGrimmoryMadeIt() {
        assertThat(MoonBookFile.of(List.of(new MoonFile("Dune.epub.po", MONDAY, "a"), new MoonFile("Emma.epub.po", MONDAY, "a"),
                new MoonFile("Emma.epub.an", MONDAY, "b"), new MoonFile("Kim.epub.po", MONDAY, "c")), file -> file.md5().equals("a") ? 1L : null))
                .filteredOn(MoonBookFile::madeHere).extracting(MoonBookFile::name).containsExactly("Dune.epub");
    }

    /** Of a position of Grimmory's and notes of Moon+'s, or the other way round, the phone has the book. */
    @Test
    void notesCanBeAsGrimmoryMadeThemToo() {
        assertThat(MoonBookFile.of(List.of(new MoonFile("Dune.epub.po", MONDAY, "a"), new MoonFile("Dune.epub.an", MONDAY, "a"), new MoonFile("Emma.epub.an", MONDAY, "a"),
                new MoonFile("Kim.epub.po", MONDAY, "b"), new MoonFile("Kim.epub.an", MONDAY, "a")), file -> file.md5().equals("a") ? 1L : null))
                .filteredOn(MoonBookFile::madeHere).extracting(MoonBookFile::name).containsExactly("Dune.epub", "Emma.epub");
    }

    @Test
    void aBookIsItsPositionAndItsNotes() {
        assertThat(MoonBookFile.of(List.of(
                new MoonFile("Dune.epub.an", MONDAY, "a"),
                new MoonFile("Dune.epub.po", TUESDAY, "b"),
                new MoonFile("Notes only.epub.an", MONDAY, "c"),
                new MoonFile("books.sync", MONDAY, "d"),
                new MoonFile(".po", MONDAY, "e")), _ -> null))
                .containsExactly(
                        new MoonBookFile("Dune.epub", TUESDAY, MONDAY, null),
                        new MoonBookFile("Notes only.epub", null, MONDAY, null));
    }

    private static MoonMatches match(List<MoonBookFile> moonBooks, GrimmoryBookFile... files) {
        return MoonBookMatcher.match(moonBooks, List.of(files), List.of());
    }

    private static MoonBookFile moon(String name) {
        return moon(name, MONDAY);
    }

    private static MoonBookFile moon(String name, Instant positionModifiedAt) {
        return new MoonBookFile(name, positionModifiedAt, null, null);
    }

    private static MoonBookFile madeHere(String name, Instant positionModifiedAt) {
        return new MoonBookFile(name, positionModifiedAt, null, 1L);
    }

    /** Each file in a book of its own. */
    private static GrimmoryBookFile file(long id, String fileName, String downloadName) {
        return new GrimmoryBookFile(id, id, true, true, fileName, Set.of(downloadName), null);
    }

    private static GrimmoryBookFile file(long id, String fileName) {
        return new GrimmoryBookFile(id, id, true, true, fileName, Set.of(), null);
    }

    /** Known to be on the phone under the one name that a download has. */
    private static GrimmoryBookFile downloaded(GrimmoryBookFile file) {
        return new GrimmoryBookFile(file.bookFileId(), file.bookId(), file.primary(), file.accessible(), file.fileName(), file.downloadNames(),
                new MoonDownload(file.downloadNames().iterator().next(), MONDAY, true, null));
    }

    private static GrimmoryBookFile hidden(GrimmoryBookFile file) {
        return new GrimmoryBookFile(file.bookFileId(), file.bookId(), file.primary(), false, file.fileName(), file.downloadNames(), file.download());
    }
}
