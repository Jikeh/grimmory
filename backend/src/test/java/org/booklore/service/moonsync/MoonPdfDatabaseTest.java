package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.progress.PdfProgress;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.service.moonsync.position.epub.DeviceCaptures;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * PDFs through the facade: pages instead of places in the text. Moon+'s positions are a phone's
 * ({@code moonsync/device/cs-for-dummies-pdf.json}), in a made-up PDF with as many pages as that book, and in the book itself when
 * {@code MOON_LOCAL_BOOKS} has it. Reading by turns is in the scenarios.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@EnumSource(MoonPdfDatabaseTest.Book.class)
class MoonPdfDatabaseTest extends MoonSyncDatabaseTest {

    enum Book { MADE_UP, OF_THE_PHONE }

    private static final DeviceCaptures PHONE = DeviceCaptures.of("cs-for-dummies-pdf");

    @Parameter
    private Book book;

    @Override
    String bookFileName() {
        return "Dummies.pdf";
    }

    @Override
    void restoreBook() throws IOException {
        if (book == Book.MADE_UP) {
            MadeUpPdf.write(file, MadeUpPdf.PAGES);
        } else {
            Files.copy(PHONE.book(), file);
        }
    }

    @BeforeEach
    @Override
    void setUp() throws IOException {
        assumeThat(book == Book.MADE_UP || PHONE.book() != null).as("%s (not committed; set MOON_LOCAL_BOOKS to a folder holding it)", PHONE).isTrue();
        super.setUp();
    }

    @AfterEach
    @Override
    void cleanUp() {
        if (book == Book.MADE_UP || PHONE.book() != null) {
            super.cleanUp();
        }
    }

    // ---- From Moon+ ----

    @Test
    void takesOverMoonsPage() {
        moonIsAt("22", 6.8, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isEqualTo("23");
        assertThat(progress().getProgressPercent()).isEqualTo(6.8f);
        assertThat(bookProgress().getPdfProgress()).as("where the reader opens the PDF").isEqualTo(23);
        assertThat(bookProgress().getPdfProgressPercent()).isEqualTo(6.8f);
        assertThat(pull()).isEmpty();
    }

    @Test
    void theLastPageMakesTheBookRead() {
        moonIsAt("337", 100, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo("338");
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    /** The reader opens the page that the percentage comes to, which isn't reading on. */
    @Test
    void withItsSwitchOffOnlyThePercentageIsTakenOver() {
        settings.getProgress().getExactToGrimmory().setPdf(false);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        settings.getProgress().getExactToMoon().setPdf(true);
        saveSettings();
        planSyncs();
        moonIsAt("22", 6.8, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(6.8f);
        assertThat(openReader(null, 6.8f)).as("nothing new").isEmpty();

        read(23);
        assertThat(inMoon()).as("only opened").isEqualTo("1738611943423*22:6.8%");
        read(24);
        assertThat(inMoon()).endsWith("*23:7.1%");
    }

    @Test
    void aPageThatThePdfDoesNotHaveGivesThePercentageAndTheHistorySaysSo() {
        moonIsAt("338", 47.1, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(47.1f);
    }

    /** Its page is added once it can be read again. */
    @Test
    void aPdfThatCannotBeReadGivesThePercentage() throws IOException {
        moonIsAt("22", 6.8, NOW);
        link();
        Files.writeString(file, "not a book");

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(6.8f);

        Files.delete(file);
        restoreBook();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo("23");
    }

    @Test
    void aPositionInAnEbookIsNoneInAPdf() {
        moonIsAt("5@0#24", 6.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.UNREADABLE);
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
    }

    /** That is where Moon+ opens it after it was installed again, and 10% of the PDF. */
    @Test
    void theFirstPageOfAShortPdfIsLeftAloneWhenGrimmoryIsFurther() throws IOException {
        assumeThat(book).isEqualTo(Book.MADE_UP);
        MadeUpPdf.write(file, 10);
        moonIsAt("7", 80, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt("0", 10, SOON);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo("8");
    }

    // ---- To Moon+ ----

    @Test
    void sendsGrimmorysPage() {
        sendToMoon();
        synced("3");
        grimmoryIsAt("23", 6.8f, SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null));
        assertThat(inMoon()).matches("\\d{13}\\*22:6\\.8%").doesNotStartWith("1738611943423");
        assertThat(sync()).isEmpty();
    }

    /** Moon+ asks about any other page. */
    @Test
    void sendsAlsoTheNextPage() {
        sendToMoon();
        synced("22");
        grimmoryIsAt("24", 7.1f, SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(inMoon()).endsWith("*23:7.1%");
    }

    /** And whatever page it says it is at by then is news. */
    @Test
    void takesOverThePageNextToTheOneItSent() {
        sendToMoon();
        synced("3");
        grimmoryIsAt("23", 6.8f, SOON);
        sync();

        moonIsAt("21", 6.5, LATER_ON);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo("22");
    }

    /** A percentage alone would leave Moon+'s old page in the file. */
    @Test
    void withItsSwitchOffNothingIsSent() {
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().getExactToMoon().setMobi(true);
        saveSettings();
        synced("3");
        String before = inMoon();
        grimmoryIsAt("23", 6.8f, SOON);

        assertThat(sync()).isEmpty();
        assertThat(inMoon()).isEqualTo(before);

        sendToMoon();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        assertThat(inMoon()).endsWith("*22:6.8%");
    }

    @Test
    void aPageThatThePdfDoesNotHaveIsNotSent() {
        sendToMoon();
        synced("3");
        String before = inMoon();
        grimmoryIsAt("339", 50, SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE));
        assertThat(inMoon()).isEqualTo(before);
    }

    /** The phone has a longer edition: a page of this one would be another text there. */
    @Test
    void nothingIsSentWhileMoonIsOnAPageThatThePdfDoesNotHave() {
        sendToMoon();
        planSyncs();
        moonIsAt("338", 47.1, NOW);
        link();
        pullOne();
        String before = inMoon();

        read(160);

        assertThat(inMoon()).isEqualTo(before);
    }

    @Test
    void theReaderDoesNotSayThatPagesAreSentToAnotherEdition() {
        sendToMoon();
        grimmoryIsAt("23", 6.8f, YESTERDAY);
        moonIsAt("338", 47.1, NOW);
        link();

        assertThat(openReader(23, 6.8f)).get().extracting(MoonReaderPlace::ask, MoonReaderPlace::sentToMoon, MoonReaderPlace::pagesSentToMoon)
                .containsExactly(true, false, false);
    }

    /** The reader saves the page that it opens. */
    @Test
    void openingItIsNotReadingOn() {
        sendToMoon();
        planSyncs();
        synced("22");
        String before = inMoon();

        read(23);
        assertThat(inMoon()).isEqualTo(before);

        read(24);
        assertThat(inMoon()).endsWith("*23:7.1%");
    }

    /** The PDF is the book's first file, so the book's percentage for PDFs is that of the EPUB. The reader doesn't open it there. */
    @Test
    void theEpubsPercentageIsNoPlaceInThePdf() {
        settings.getProgress().getExactToGrimmory().setPdf(false);
        sendToMoon();
        planSyncs();
        synced("22");
        String before = inMoon();
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), "epubcfi(/6/2!/4/2,/1:0,/3:5)", 80, SOON);
        assertThat(bookProgress().getPdfProgressPercent()).isEqualTo(80);

        PdfProgress opened = bookService.getBook(bookId, false).getPdfProgress();
        assertThat(opened.getPage()).isNull();
        assertThat(opened.getPercentageInFile()).as("where the reader opens the PDF").isEqualTo(6.8f);
        assertThat(openReader(null, opened.getPercentageInFile())).isEmpty();

        read(23);
        assertThat(inMoon()).as("only opened").isEqualTo(before);
    }

    @Test
    void openingAnUnreadPdfOfABookWhoseEpubWasReadIsNotReadingOn() {
        sendToMoon();
        planSyncs();
        moonIsAt("0", 0.2, YESTERDAY);
        link();
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), "epubcfi(/6/2!/4/2,/1:0,/3:5)", 60, NOW);
        assertThat(bookService.getBook(bookId, false).getPdfProgress().getPercentageInFile()).isNull();
        String before = inMoon();

        read(1);

        assertThat(inMoon()).isEqualTo(before);
        read(2);
        assertThat(inMoon()).endsWith("*1:0.5%");
    }

    /** The reader opens an e-book where the book's other file was read, but not a PDF. */
    @Test
    void readingOnToWhereTheEpubIsCounts() {
        sendToMoon();
        planSyncs();
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), "epubcfi(/6/2!/4/2,/1:0,/3:5)", 40, YESTERDAY);
        moonIsAt("67", 20.1, NOW);
        link();
        pullOne();

        read(135);

        assertThat(inMoon()).endsWith("*134:39.9%");
    }

    // ---- After readsync ----

    /** It gave Grimmory Moon+'s number, which counts from 0, with the percentage of the right page. */
    @Test
    void theFirstSyncCorrectsThePageThatReadsyncGave() {
        sendToMoon();
        grimmoryIsAt("22", 6.8f, TOMORROW);
        moonIsAt("22", 6.8, NOW);
        link();
        String before = inMoon();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED));

        assertThat(progress().getPositionData()).isEqualTo("23");
        assertThat(inMoon()).isEqualTo(before);
        assertThat(sync()).isEmpty();
    }

    /** Read in Grimmory's reader, which gives page 22 its own percentage. */
    @Test
    void thePageBeforeMoonsIsNotTakenForReadsyncs() {
        sendToMoon();
        grimmoryIsAt("22", 6.5f, TOMORROW);
        moonIsAt("22", 6.8, NOW);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.GRIMMORY_NEWER, MoonSyncResult.APPLIED);
        assertThat(inMoon()).endsWith("*21:6.5%");
    }

    /** Which readsync writes the other way round: Grimmory's number as it is, with the percentage that Grimmory gives it. */
    @Test
    void aPageThatReadsyncSentToMoonIsNotCorrectedInGrimmory() {
        grimmoryIsAt("23", 6.8f, TOMORROW);
        moonIsAt("23", 6.8, NOW);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsOnly(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(progress().getPositionData()).isEqualTo("23");
    }

    /** Each of a book's files has a place of its own. */
    @Test
    void anEpubOfTheSameBookHasNothingToDoWithIt() {
        sendToMoon();
        synced("22");
        String before = inMoon();
        long epub = addAnotherFile(BookFileType.EPUB);
        grimmoryIsAt(epub, "epubcfi(/6/2!/4/2,/1:0,/3:5)", 80, SOON);

        assertThat(sync()).isEmpty();
        assertThat(inMoon()).isEqualTo(before);
        assertThat(progress().getPositionData()).isEqualTo("23");
    }

    @Test
    void undoGoesBackToThePageBefore() {
        sendToMoon();
        synced("50");
        grimmoryIsAt("100", 29.6f, SOON);
        moonIsAt("22", 6.8, LATER_ON);
        pullOne();
        assertThat(progress().getPositionData()).isEqualTo("23");

        controller.undo(bookId, controller.getBookChoices(bookId).undoable().getFirst().id());

        assertThat(progress().getPositionData()).isEqualTo("100");
        assertThat(inMoon()).endsWith("*99:29.5%");
    }

    @Test
    void sendsAReaderBackThatIsStillOnAnUndonePage() {
        sendToMoon();
        synced("50");
        moonIsAt("22", 6.8, LATER_ON);
        pullOne();
        controller.undo(bookId, controller.getBookChoices(bookId).undoable().getFirst().id());

        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(null, 23, 6.8f, true))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isTrue();
            assertThat(place.page()).isEqualTo(51);
            assertThat(place.cfi()).isNull();
        });
    }

    /** Page 1 isn't 0%, but opening an unread PDF there isn't reading on either. */
    @Test
    void openingAShortPdfAfterUndoIsNotReadingOn() {
        assumeThat(book).isEqualTo(Book.MADE_UP);
        MadeUpPdf.write(file, 10);
        sendToMoon();
        planSyncs();
        synced("6");
        controller.undo(bookId, controller.getBookChoices(bookId).undoable().getFirst().id());
        String before = inMoon();

        readPage(userId, bookFileId, "1", 10);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(inMoon()).isEqualTo(before);
    }

    // ---- What the phone wrote ----

    @Test
    void whatThePhoneWroteComesHereAndGoesBackAsItWas() {
        sendToMoon();
        assertThat(PHONE.positions()).hasSizeGreaterThanOrEqualTo(5);
        Instant at = NOW;
        for (DeviceCaptures.Position captured : PHONE.positions()) {
            neverRead();
            at = at.plus(Duration.ofHours(1));
            drive.advance(Duration.between(drive.instant(), at));
            store.write(MoonFile.positionName(bookFileName()), captured.raw().getBytes(UTF_8));
            link();

            assertThat(pull()).as(captured.id()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                    .containsExactly(tuple(MoonSyncResult.APPLIED, null));
            String page = progress().getPositionData();
            float percent = progress().getProgressPercent();

            grimmoryIsAt("150", 44.4f, at.plusSeconds(60));
            sync();
            assertThat(inMoon()).endsWith("*149:44.3%");
            grimmoryIsAt(page, percent, at.plusSeconds(120));
            sync();
            assertThat(withoutDevice(inMoon())).as(captured.id()).isEqualTo(withoutDevice(captured.raw()));
        }
    }

    // ---- In the reader ----

    @Test
    void theReaderAsksAboutAnotherPageAndJumps() {
        sendToMoon();
        synced("22");
        moonIsAt("99", 29.5, LATER_ON);

        MoonReaderPlace asked = openReader(23, 6.8f).orElseThrow();

        assertThat(asked.ask()).isTrue();
        assertThat(asked.moonPlace()).isEqualTo("99");
        assertThat(asked.page()).isEqualTo(100);
        assertThat(asked.cfi()).isNull();
        assertThat(asked.percent()).isEqualTo(29.6f);
        assertThat(asked.sentToMoon()).isTrue();
        assertThat(progress().getPositionData()).as("until it is answered").isEqualTo("23");

        assertThat(controller.jumpToMoon(bookId, bookFileId, asked.moonPlace())).extracting(MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo("100");
        assertThat(openReader(100, 29.6f)).isEmpty();
    }

    @Test
    void stayIsRememberedByThePageAndSendsGrimmorys() {
        sendToMoon();
        synced("22");
        moonIsAt("99", 29.5, LATER_ON);
        MoonReaderPlace asked = openReader(23, 6.8f).orElseThrow();

        assertThat(controller.stayInGrimmory(bookId, bookFileId, asked.moonPlace())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(inMoon()).endsWith("*22:6.8%");
        assertThat(openReader(23, 6.8f)).isEmpty();
    }

    /** Within 1% of the book, as in any other. */
    @Test
    void theReaderOpensAPageNearbyWithoutAsking() {
        synced("22");
        moonIsAt("24", 7.3, LATER_ON);

        MoonReaderPlace place = openReader(23, 6.8f).orElseThrow();

        assertThat(place.ask()).isFalse();
        assertThat(place.page()).isEqualTo(25);
        assertThat(progress().getPositionData()).isEqualTo("25");
    }

    @Test
    void withoutExactPlacesTheReaderGetsThePercentage() {
        settings.getProgress().getExactToGrimmory().setPdf(false);
        saveSettings();
        moonIsAt("99", 29.5, NOW);
        link();

        MoonReaderPlace asked = openReader(null, null).orElseThrow();

        assertThat(asked.ask()).isTrue();
        assertThat(asked.page()).isNull();
        assertThat(asked.percent()).isEqualTo(29.6f);
    }

    /** A comic's page is a number, too. */
    @Test
    void theReaderDoesNotTakeAComicsPageForThePdfs() {
        synced("22");
        grimmoryIsAt(addAnotherFile(BookFileType.CBX), "23", 90, SOON);

        assertThat(openReader(23, 6.8f)).isEmpty();
    }

    // ---- Steps ----

    private void sendToMoon() {
        settings.getProgress().getExactToMoon().setPdf(true);
        saveSettings();
    }

    /** As the reader does, and the sync that follows once nobody has read on for a while. */
    private void read(int page) {
        readPage(userId, bookFileId, String.valueOf(page), Math.round(1000f * page / MadeUpPdf.PAGES) / 10f);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    private Optional<MoonReaderPlace> openReader(Integer page, Float percent) {
        return controller.openReader(bookId, bookFileId, new MoonReaderOpening(null, page, percent, false));
    }

    private String inMoon() {
        return new String(store.read(MoonFile.positionName(bookFileName())).orElseThrow(), UTF_8);
    }

    private static String withoutDevice(String position) {
        return position.substring(position.indexOf('*'));
    }

    private void neverRead() {
        historyRepository.deleteAll();
        progressRepository.deleteAll();
        bookProgressRepository.deleteAll();
        forgetState();
    }
}
