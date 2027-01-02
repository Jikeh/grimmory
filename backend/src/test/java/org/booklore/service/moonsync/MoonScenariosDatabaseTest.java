package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings.DeviceId;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.emulator.MoonReader.SyncDownMode;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Someone reads a book by turns on the phone and in Grimmory. After every step that brings one side to the other, both have to
 * be at the same passage of the text, or the same page of a PDF ({@link #assertSamePassage}).
 *
 * <p>The phone, Moon+'s folder and the time are the subclass's: the emulated Moon+ with a folder in memory or on Google Drive,
 * or Moon+ itself. So a step only relies on what a phone can do, and asks the folder where Moon+ is: a real phone turns
 * whole pages.
 */
abstract class MoonScenariosDatabaseTest extends MoonSyncDatabaseTest {

    /**
     * In characters. On a phone held upright a line isn't longer: with a word cut in two, one had 64 before the hyphen. Moon+ can give
     * the line before or after as its place.
     */
    static final int ONE_LINE = 70;

    @Parameter
    ScenarioBook book;
    MoonReader phone;
    MoonStore folder;
    MoonBook onPhone;
    /** The device ID that Moon+ writes, once it was read on. */
    String phonesId;

    /** The folder that Moon+ syncs to. */
    abstract MoonStore folder() throws IOException;

    abstract MoonReader phone();

    /** Whatever happens from here on is later than what happened before, for both sides. */
    abstract void timePasses();

    abstract Instant now();

    /** Whether the phone has a copy of the book under this name, or gets it when it is opened. */
    abstract boolean isOnPhone(String moonFileName);

    /** How far from the place that was meant a page can start on the phone, in characters. */
    abstract int tolerance();

    /** Moon+ and Grimmory know a book by its file's name. */
    @Override
    String bookFileName() {
        return book.path().getFileName().toString();
    }

    @Override
    void restoreBook() throws IOException {
        Files.copy(book.path(), file);
    }

    @BeforeEach
    @Override
    void setUp() throws IOException {
        assumeThat(book.unsuitable()).as("Not used: %s, %s", book, book.unsuitable()).isNull();
        super.setUp();
        folder = folder();
        factory().store = folder;
        setExact(settings.getProgress().getExactToMoon(), true);
        saveSettings();
        planSyncs();
        onPhone = RealPhone.onPhone(bookFileName());
        phone = phone();
    }

    @AfterEach
    @Override
    void cleanUp() {
        if (book.unsuitable() == null) {
            super.cleanUp();
        }
    }

    // ---- Read on the phone ----

    @Test
    void whatIsReadOnThePhoneShowsOnTheBooksPage() {
        readOnPhone(book.at(20));
        link();
        assertTakenOver(pull());
        assertSamePassage();
        assertThat(pull()).isEmpty();

        readOnPhone(book.at(60));
        assertTakenOver(pull());
        assertSamePassage();
    }

    @Test
    void theReaderAsksAndJumps() {
        bothAt(book.at(20));
        readOnPhone(book.at(60));
        String before = progress().getPositionData();

        MoonReaderPlace asked = openReader().orElseThrow();
        assertThat(asked.ask()).isTrue();
        assertThat(progress().getPositionData()).as("until it is answered").isEqualTo(before);
        assertTakenOver(controller.jumpToMoon(bookId, bookFileId, asked.moonPlace()));

        assertThat(progress().getPositionData()).isEqualTo(book.isPdf() ? String.valueOf(asked.page()) : asked.cfi());
        assertSamePassage();
        assertThat(openReader()).isEmpty();
    }

    @Test
    void theReaderAsksAndStaysAndThePhoneFollows() {
        bothAt(book.at(60));
        readOnPhone(book.at(20));

        MoonReaderPlace asked = openReader().orElseThrow();
        assertThat(asked.ask()).isTrue();
        timePasses();
        assertThat(controller.stayInGrimmory(bookId, bookFileId, asked.moonPlace())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertSamePassage();
        assertThePhoneFollows();
    }

    // ---- Read in Grimmory ----

    @Test
    void whatIsReadInGrimmoryGoesToThePhone() {
        bothAt(book.at(20));

        readHere(book.at(60));
        stopReadingHere();

        assertSamePassage();
        assertThePhoneFollows();
    }

    /** Grimmory makes the file that Moon+ would have made, and Moon+ asks about it the first time that it opens the book. */
    @Test
    void aBookStartedHereGoesOnOnAPhoneThatNeverHadItOpen() {
        assumeThat(folder.find(positionName())).as("Moon+'s file of %s", book).isEmpty();
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        readHere(book.at(20));
        readHere(book.at(60));
        stopReadingHere();
        assertSamePassage();
        MoonFile sent = folder.find(positionName()).orElseThrow();
        String grimmorysId = inMoon().deviceId();
        String read = progress().getPositionData();

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).as("Moon+ asks whether to go to %s", placeInMoon()).isTrue();
        phone.answerPrompt(PromptAnswer.OK);
        phone.close();
        assertThat(folder.find(positionName()).orElseThrow()).as("Moon+'s own upload").isNotEqualTo(sent);
        assertThat(inMoon().deviceId()).isNotEqualTo(grimmorysId);
        assertSamePassage();
        assertThat(sync()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(read);

        readOnPhone(book.at(20)); // in a short book, 80 can be the same place as 60
        assertTakenOver(pull());
        assertSamePassage();
    }

    /** The phone names a download by its title and author. A test book's name is like that: "TEST - ULYSSES.epub" would be ULYSSES's TEST. */
    @Test
    void aBookThatThePhoneDownloadedFromTheCatalogGoesOnThere() {
        String downloaded = nameLikeADownload();
        download();
        nameOnPhone(downloaded);

        readHere(book.at(20));
        readHere(book.at(60));
        stopReadingHere();
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::moonFileName).containsExactly(downloaded);
        assertSamePassage();

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).as("Moon+ asks whether to go to %s", placeInMoon()).isTrue();
        phone.answerPrompt(PromptAnswer.OK);
        phone.close();
        assertSamePassage();
        assertThat(sync()).isEmpty();
    }

    /** Read here first, and then fetched from the catalog: the place gets the name that the phone gives it. */
    @Test
    void aBookThatIsDownloadedAfterItWasReadHereGoesOnThere() {
        String downloaded = nameLikeADownload();
        assumeOlderNameIsFree();
        readHere(book.at(20));
        readHere(book.at(60));
        stopReadingHere();
        assertThat(folder.list()).extracting(MoonFile::name).contains(MoonFile.positionName(fileNameHere())).doesNotContain(MoonFile.positionName(downloaded));

        download();
        runPlanned(Duration.ZERO);
        assertThat(folder.list()).extracting(MoonFile::name).contains(MoonFile.positionName(downloaded)).doesNotContain(MoonFile.positionName(fileNameHere()));
        nameOnPhone(downloaded);
        timePasses();
        phone.open(onPhone);

        assertThat(phone.isPromptShown()).isTrue();
        phone.answerPrompt(PromptAnswer.OK);
        phone.close();
        assertSamePassage();
        assertThat(sync()).isEmpty();
    }

    /** The phone has the book from before, read there to some place, and now it gets a second copy from the catalog. */
    @Test
    void aDownloadGoesOnWhereAnOlderCopyOnThePhoneWasRead() {
        String downloaded = nameLikeADownload();
        assumeOlderNameIsFree();
        nameOnPhone(fileNameHere());
        readOnPhone(book.at(20));
        link();
        assertTakenOver(pull());
        readOnPhone(book.at(60));

        download();
        runPlanned(Duration.ZERO);
        assertThat(folder.list()).extracting(MoonFile::name).contains(MoonFile.positionName(downloaded)).doesNotContain(MoonFile.positionName(fileNameHere()));
        nameOnPhone(downloaded);
        assertSamePassage();
        timePasses();
        phone.open(onPhone);

        assertThat(phone.isPromptShown()).as("although the place was read on this phone").isTrue();
        phone.answerPrompt(PromptAnswer.OK);
        phone.close();
        assertSamePassage();
        assertThat(sync()).isEmpty();
    }

    /** Moon+ writes its old place over the one that was sent, as nobody wanted to go there. */
    @Test
    void anOldPlaceThatThePhoneUploadsAfterGrimmorysWasSentIsLeftAlone() {
        bothAt(book.at(20));
        String old = placeInMoon();
        readHere(book.at(60));
        stopReadingHere();
        String read = progress().getPositionData();
        timePasses();
        phone.forceStop(); // or Moon+ would remember for 5 minutes that it uploaded the old place already
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).isTrue();
        phone.answerPrompt(PromptAnswer.CANCEL);
        phone.close();
        assertThat(placeInMoon()).isEqualTo(old);

        List<MoonSyncHistoryEntry> skipped = sync();
        assertThat(skipped).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(read);
        assertThat(placeInMoon()).as("someone may have gone back there").isEqualTo(old);
        assertThat(openReader()).hasValueSatisfying(asked -> assertThat(asked.skipped()).isEqualTo(MoonSyncResult.STALE));

        timePasses();
        controller.keepGrimmory(bookId, skipped.getFirst().id());
        assertSamePassage();
        assertThePhoneFollows();
    }

    /** Within 80 characters Moon+ doesn't ask, and nobody has to be sent there. */
    @Test
    void thePhoneOnlyAsksAboutAPlaceFurtherAwayThanALineOrTwo() {
        assumeThat(book.isPdf()).as("%s has pages", book).isFalse();
        bothAt(book.at(40));
        String place = placeInMoon();
        readHere(after(place, 50));
        stopReadingHere();
        assertThat(placeInMoon()).isNotEqualTo(place);
        String read = progress().getPositionData();

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).isFalse();
        phone.close();
        assertThat(pull()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(read);

        readHere(after(place, 200));
        stopReadingHere();
        assertSamePassage();
        assertThePhoneFollows();
    }

    /** And however little that is of the book, Grimmory follows to the page next to it, too. */
    @Test
    void thePhoneAsksAboutTheNextPageOfAPdf() {
        assumeThat(book.isPdf()).as("%s has pages", book).isTrue();
        bothAt(book.at(40));
        readHere(pageAfter(placeInMoon()));
        stopReadingHere();
        assertSamePassage();
        assertThePhoneFollows();

        readOnPhone(pageAfter(placeInMoon()));
        assertTakenOver(sync());
        assertSamePassage();
    }

    @Test
    void grimmorysOwnDeviceIdMakesThePhoneAsk() {
        assertThatThePhoneAsks(DeviceId.GRIMMORY, true);
    }

    @Test
    void thePhoneIgnoresItsOwnDeviceId() {
        assertThatThePhoneAsks(DeviceId.BORROWED, false);
    }

    /** On opening the book and on coming back to it. "Sync from cloud" asks whoever's ID it is. */
    void assertThatThePhoneAsks(DeviceId mode, boolean asks) {
        settings.getProgress().setDeviceId(mode);
        saveSettings();
        bothAt(book.at(20));
        settleOnPhone();
        readHere(book.at(60));
        stopReadingHere();
        assertThat(inMoon().deviceId().equals(phonesId)).isEqualTo(mode == DeviceId.BORROWED);

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).as("on opening").isEqualTo(asks);
        if (asks) {
            phone.answerPrompt(PromptAnswer.CANCEL);
        }
        phone.pauseAndResume();
        assertThat(phone.isPromptShown()).as("on coming back").isEqualTo(asks);
        if (!asks) {
            phone.syncDown(SyncDownMode.FORCED);
            assertThat(phone.isPromptShown()).as("on \"Sync from cloud\"").isTrue();
        }
        answerOkAndClose();

        assertSamePassage();
        assertThat(sync()).isEmpty();
    }

    // ---- Nobody reads ----

    @Test
    void syncingAgainWithNothingReadChangesNothing() {
        bothAt(book.at(20));
        readHere(book.at(60));
        stopReadingHere();
        assertThePhoneFollows();
        String place = placeInMoon();
        MoonFile sent = folder.find(positionName()).orElseThrow();
        UserBookFileProgressEntity read = progress();
        long entries = historyRepository.count();

        timePasses();
        readHere(book.at(60)); // the reader saves the page it opens
        stopReadingHere();
        for (int time = 0; time < 3; time++) {
            assertThat(pull()).isEmpty();
            assertThat(sync()).isEmpty();
            assertThat(openReader()).isEmpty();
        }
        assertThat(folder.find(positionName())).hasValue(sent);

        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).isFalse();
        phone.close();
        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(place);
        assertThat(progress().getPositionData()).isEqualTo(read.getPositionData());
        assertThat(historyRepository.count()).isEqualTo(entries);
    }

    // ---- Going back ----

    @Test
    void goingBackOnThePhoneIsFollowed() {
        bothAt(book.at(80));
        readOnPhone(book.at(30));

        assertTakenOver(sync());
        assertSamePassage();
    }

    @Test
    void goingBackInGrimmoryIsFollowed() {
        bothAt(book.at(80));
        readHere(book.at(30));
        stopReadingHere();

        assertSamePassage();
        assertThePhoneFollows();
    }

    /** Moon+ may have been installed again. */
    @Test
    void thePhoneAtTheStartOfTheBookIsAskedAbout() {
        bothAt(book.at(60));
        String read = progress().getPositionData();
        readOnPhone(start());

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo(read);
        MoonReaderPlace asked = openReader().orElseThrow();
        assertThat(asked.skipped()).isEqualTo(MoonSyncResult.BACKWARDS);

        timePasses();
        controller.stayInGrimmory(bookId, bookFileId, asked.moonPlace());
        assertSamePassage();
        assertThePhoneFollows();
    }

    // ---- The first sync ----

    /** Each side has a place that the other doesn't know, whichever was read last. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFirstSyncAsksAndThePhonesPlaceCanBeUsed(boolean isPhoneNewer) {
        readBefore(isPhoneNewer);

        MoonSyncHistoryEntry asked = askedInTheFirstSync();

        assertThat(controller.useMoon(bookId, asked.id())).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        assertSamePassage();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theFirstSyncAsksAndGrimmorysPlaceCanBeKept(boolean isPhoneNewer) {
        readBefore(isPhoneNewer);

        MoonSyncHistoryEntry asked = askedInTheFirstSync();
        timePasses();

        assertThat(controller.keepGrimmory(bookId, asked.id())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result).containsExactly(
                tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertSamePassage();
        assertThePhoneFollows();
    }

    private void readBefore(boolean isPhoneNewer) {
        if (isPhoneNewer) {
            readHere(book.at(20));
            readOnPhone(book.at(70));
        } else {
            readOnPhone(book.at(70));
            readHere(book.at(20));
        }
        link();
    }

    private MoonSyncHistoryEntry askedInTheFirstSync() {
        String here = progress().getPositionData();
        String there = placeInMoon();
        List<MoonSyncHistoryEntry> entries = sync();
        assertThat(entries).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APART);
        assertThat(progress().getPositionData()).isEqualTo(here);
        assertThat(placeInMoon()).isEqualTo(there);
        return entries.getFirst();
    }

    // ---- Steps ----

    /** The phone was read there, and Grimmory followed. */
    void bothAt(String place) {
        readOnPhone(place);
        link();
        assertTakenOver(pull());
        assertSamePassage();
    }

    /** Whatever Moon+ asks on opening, it is to stay where it is and go to the place from there. */
    void readOnPhone(String place) {
        timePasses();
        Optional<MoonFile> before = folder.find(positionName());
        phone.open(onPhone);
        if (phone.isPromptShown()) {
            phone.answerPrompt(PromptAnswer.CANCEL);
        }
        phone.readTo(pageOnPhone(place));
        phone.close();
        phonesId = inMoon().deviceId();
        assertThat(folder.find(positionName())).as("Moon+'s own upload").isNotEqualTo(before);
    }

    /**
     * In a MOBI book Moon+ can give a page another percentage once the book is opened again (14.7% and then 11.8%). It uploads the
     * place again for that alone, also on leaving Moon+ for another app, and then over a position that was just sent.
     */
    void settleOnPhone() {
        String place = placeInMoon();
        timePasses();
        phone.open(onPhone);
        phone.close();
        assertThat(placeInMoon()).isEqualTo(place);
    }

    static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    MoonPage pageOnPhone(String place) {
        if (book.isPdf()) {
            return MoonPage.of(0, 0, Long.parseLong(place), book.percentOfPage(place));
        }
        MoonPosition.Epub at = parse(place);
        return MoonPage.of(at.chapter(), at.split(), at.offset(), percent(place));
    }

    /** A page that starts there, as the reader saves it. */
    void readHere(String place) {
        timePasses();
        if (book.isPdf()) {
            readPage(userId, bookFileId, pageAfter(place), Math.round(book.percentOfPage(place) * 10) / 10f); // counted from 1
        } else {
            String end = after(place, ScenarioBook.PAGE);
            readPage(userId, bookFileId, page(place, end), percent(end));
        }
        transactionTemplate.executeWithoutResult(_ -> progress().setLastReadTime(now()));
    }

    void stopReadingHere() {
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    Optional<MoonReaderPlace> openReader() {
        String here = progress().getPositionData();
        return controller.openReader(bookId, bookFileId, new MoonReaderOpening(book.isPdf() ? null : here, book.isPdf() ? Integer.valueOf(here) : null,
                progress().getProgressPercent(), false));
    }

    /** Moon+ asks about the place it was sent, goes there and says so, which is no news to Grimmory. */
    void assertThePhoneFollows() {
        String read = progress().getPositionData();
        timePasses();
        phone.open(onPhone);
        assertThat(phone.isPromptShown()).as("Moon+ asks whether to go to %s", placeInMoon()).isTrue();
        answerOkAndClose();

        assertSamePassage();
        assertThat(sync()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(read);
    }

    /** Until Moon+ says where it is, the folder has the position it was sent, which says nothing about the phone. */
    void answerOkAndClose() {
        MoonFile sent = folder.find(positionName()).orElseThrow();
        phone.answerPrompt(PromptAnswer.OK);
        phone.close();
        assertThat(folder.find(positionName()).orElseThrow()).as("Moon+'s own upload").isNotEqualTo(sent);
        assertThat(inMoon().deviceId()).isEqualTo(phonesId);
    }

    static void assertTakenOver(List<MoonSyncHistoryEntry> entries) {
        assertThat(entries).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED, null));
    }

    /** The first line of Grimmory's page is where Moon+ is. */
    void assertSamePassage() {
        assertSamePassage(tolerance());
    }

    void assertSamePassage(int tolerance) {
        String cfi = progress().getPositionData();
        if (book.isPdf()) {
            assertThat(cfi).as("the page that is %s in Moon+", placeInMoon()).isEqualTo(pageAfter(placeInMoon()));
            return;
        }
        MoonPosition.Epub moon = (MoonPosition.Epub) inMoon();
        assertThat(book.passages().distance(cfi, moon.chapter(), moon.split(), moon.offset(), tolerance))
                .as("Moon+ at %s: \"%s\", Grimmory at %s: \"%s\"", placeInMoon(), book.passages().onPhone(moon.chapter(), moon.split(), moon.offset()),
                        cfi, book.passages().inReader(cfi))
                .isPresent();
    }

    String positionName() {
        return MoonFile.positionName(onPhone == null ? bookFileName() : onPhone.fileName());
    }

    /**
     * Gives the book a title and an author here, and its file another name, and starts books in Moon+.
     *
     * @return what Moon+ calls it when it downloads it
     */
    String nameLikeADownload() {
        String downloaded = downloadName();
        assumeThat(SyncedBooks.typeOf(file)).as("Moon+ can't use an AZW3 from the catalog").isNotEqualTo(BookFileType.AZW3);
        assumeThat(folder.find(MoonFile.positionName(downloaded))).as("Moon+'s file of %s", book).isEmpty();
        nameForDownload();
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        return downloaded;
    }

    /** For {@link #fileNameHere}, which an older copy on the phone has. */
    private void assumeOlderNameIsFree() {
        assumeThat(isOnPhone(fileNameHere())).as("The phone has a copy of %s as %s", book, fileNameHere()).isTrue();
        assumeThat(folder.find(MoonFile.positionName(fileNameHere()))).as("Moon+'s file of that copy").isEmpty();
    }

    /** What a file is called on the phone, when that isn't its name in Grimmory. */
    void nameOnPhone(String name) {
        onPhone = RealPhone.onPhone(name);
    }

    String fileNameHere() {
        return transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getFileName());
    }

    /** What is in Moon+'s folder, whoever wrote it. */
    MoonPosition inMoon() {
        return MoonPosition.parse(new String(folder.read(positionName()).orElseThrow(), UTF_8));
    }

    /** Where Moon+ opens a book that it doesn't know. */
    String start() {
        return book.isPdf() ? "0" : START;
    }

    /** In a PDF. Also what Grimmory calls the page itself, as Moon+ counts from 0. */
    static String pageAfter(String place) {
        return String.valueOf(Integer.parseInt(place) + 1);
    }

    String placeInMoon() {
        return MoonPlace.keyOf(inMoon());
    }

    static String after(String place, int characters) {
        MoonPosition.Epub at = parse(place);
        return ScenarioBook.key(at.chapter(), at.split(), at.offset() + characters);
    }

    private static MoonPosition.Epub parse(String place) {
        return (MoonPosition.Epub) MoonPosition.parse("1*" + place + ":0.0%");
    }
}
