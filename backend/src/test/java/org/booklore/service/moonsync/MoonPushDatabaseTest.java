package org.booklore.service.moonsync;

import org.booklore.config.security.userdetails.KoreaderUserDetails;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.progress.KoreaderProgress;
import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.dto.request.ReadProgressRequest;
import org.booklore.model.dto.request.ReadingSessionRequest;
import org.booklore.model.dto.settings.MoonSyncSettings.DeviceId;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ResetProgressType;
import org.booklore.repository.AppSettingsRepository;
import org.booklore.service.ReadingSessionService;
import org.booklore.service.koreader.KoreaderService;
import org.booklore.service.moonsync.emulator.EmulatedMoonReader;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.emulator.MoonSettings;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Sending Grimmory's position to Moon+, whose side is played by {@link EmulatedMoonReader}. */
@DatabaseTest
class MoonPushDatabaseTest extends MoonSyncDatabaseTest {

    private static final String PHONE = "1738611943423";
    private static final String POSITION = "Ulysses.epub.po";
    private static final String NOTES = "Ulysses.epub.an";
    /** What Grimmory's reader saves when it opens the book for the first time (foliate in Chromium). */
    private static final String FIRST_PAGE = "epubcfi(/6/2!/4/2[titlepage],,/2)";
    private static final MoonBook ON_PHONE = new MoonBook("/sdcard/Books/Ulysses.epub", "Ulysses", 1);

    @Autowired
    private ReadingSessionService sessionService;
    @Autowired
    private KoreaderService koreaderService;
    @Autowired
    private AppSettingsRepository appSettingsRepository;

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        doReturn(mock(ScheduledFuture.class)).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        clearInvocations(taskScheduler);
    }

    @AfterEach
    void forgetDeviceId() {
        Optional.ofNullable(appSettingsRepository.findByName(MoonDeviceId.NAME)).ifPresent(appSettingsRepository::delete);
    }

    // ---- What is sent ----

    @Test
    void sendsTheTopOfGrimmorysPage() {
        synced(PLACE);
        grimmoryIsAt(page(LATER, EVEN_LATER), percent(EVEN_LATER), SOON);
        drive.advance(Duration.ofHours(1));

        MoonSyncHistoryEntry entry = syncOne();

        assertThat(entry).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note,
                MoonSyncHistoryEntry::moonPlace, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null, LATER, false);
        MoonPosition.Epub sent = sent();
        assertThat(sent.deviceId()).matches("\\d{13}").isNotEqualTo(PHONE);
        assertThat(sent.serialize()).isEqualTo(sent.deviceId() + "*" + LATER + ":" + cutOff(percent(LATER)) + "%");
        assertThat(progress().getPositionData()).as("Grimmory stays").isEqualTo(page(LATER, EVEN_LATER));
        assertThat(sync()).isEmpty();
        assertThat(pull()).isEmpty();
    }

    @Test
    void thePhoneGoesThereAndGrimmoryDoesNotTakeItBack() {
        EmulatedMoonReader phone = phoneAt(PLACE);
        link();
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        String page = page(LATER, EVEN_LATER);
        grimmoryIsAt(page, percent(EVEN_LATER), SOON);
        drive.advance(Duration.ofHours(1));
        syncOne();

        phone.open(ON_PHONE);
        assertThat(phone.isPromptShown()).isTrue();
        phone.answerPrompt(PromptAnswer.OK);
        assertThat(phone.page().offset()).isEqualTo(35533);
        // The start of the line that holds the place, with a percentage of its own.
        phone.readTo(MoonPage.of(15, 0, 35533 - 45, 33.9));
        drive.advance(Duration.ofMinutes(5));
        phone.close();

        assertThat(sent().deviceId()).isEqualTo(PHONE);
        assertThat(sync()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(page);

        phone.open(ON_PHONE);
        assertThat(phone.isPromptShown()).isFalse();
        phone.readTo(MoonPage.of(15, 1, 0, 37.2));
        drive.advance(Duration.ofMinutes(5));
        phone.close();
        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi("15@1#0"));
    }

    /** The phone went there after someone had read on in Grimmory, but nobody has read on in Moon+. */
    @Test
    void thePhoneGoingWhereItWasSentIsNotReadingOn() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        syncOne();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
        moonIsAt("15@0#35500", 33.9, LATER_ON.plusSeconds(60));

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::moonPlace)
                .containsExactly(MoonSyncDirection.TO_MOON, EVEN_LATER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void whereThePhoneWasSentEarlierIsAnOldPosition() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        syncOne();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
        syncOne();
        moonIsAt("15@0#35500", 33.9, TOMORROW);

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    /** Answered Cancel, the phone writes its old place again over the one that was sent. */
    @Test
    void whatThePhoneWroteItsOldPlaceOverIsSentAgainWhenAsked() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        syncOne();
        moonIsAt(PLACE, 33.8, LATER_ON);

        MoonSyncHistoryEntry skipped = syncOne();
        assertThat(skipped.result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(sync()).isEmpty();
        assertThat(placeSent()).as("someone may have gone back there").isEqualTo(PLACE);
        assertThat(controller.keepGrimmory(bookId, skipped.id())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(placeSent()).isEqualTo(LATER);
        assertThat(sync()).isEmpty();
        assertThat(historyRepository.findAll()).as("each time it was sent").filteredOn(entry -> LATER.equals(entry.getMoonPlace())).hasSize(2);
    }

    /** An old upload over a place of Moon+'s own: the phone may really have gone back there. */
    @Test
    void anOldPositionOverMoonsOwnIsLeftAlone() {
        synced(PLACE);
        moonIsAt(LATER, 33.9, SOON);
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(sync()).isEmpty();
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void theEndOfTheBookIs100Percent() {
        synced(PLACE);
        grimmoryIsAt(cfi("24@0#1914"), 100, SOON);

        syncOne();

        assertThat(sent().serialize()).endsWith("*24@0#1914:100%");
    }

    @Test
    void countsAsMoonsHighlightsInTheBookSayItDoes() {
        MoonRenderMode untrimmed = new MoonRenderMode(false, false);
        EpubPackage epub = EpubPackage.read(file);
        int offset = new MoonCfiConverter(epub, untrimmed).startInMoon(cfi(LATER), 15).orElseThrow().offset();
        assertThat(offset).isNotEqualTo(35533);
        String shown = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(15).orElseThrow(), epub, untrimmed).rendered(0).text()
                .substring(offset, offset + 20);
        store.write(NOTES, MoonAnnotationFile.parseText(String.join("\n", "1000", "indent:true", "trim:true", "#", "1", "Ulysses", "/Ulysses.epub",
                "/ulysses.epub", "15", "0", String.valueOf(offset), "20", "1996532479", String.valueOf(NOW.toEpochMilli()), "", "", shown,
                "0", "0", "0", "")).toBytes());
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo("15@0#" + offset);
    }

    // ---- When ----

    @Test
    void sendsNothingWhenNobodyReadOnInGrimmory() {
        synced(PLACE);
        byte[] before = store.read(POSITION).orElseThrow();
        assertThat(sync()).isEmpty();
        // The reader saves the page it shows.
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);

        assertThat(sync()).isEmpty();
        assertThat(store.read(POSITION)).hasValue(before);
    }

    @Test
    void openingTheBooksPageSendsNothing() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        assertThat(pull()).isEmpty();
        assertThat(sent().deviceId()).isEqualTo(PHONE);
    }

    @Test
    void takesOverMoonsPositionInsteadWhenThatIsNewer() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        moonIsAt(EVEN_LATER, 35.7, LATER_ON);

        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);
        assertThat(sent().deviceId()).isEqualTo(PHONE);
        assertThat(sync()).isEmpty();
    }

    @Test
    void whatGrimmoryKeptBecauseItIsNewerGoesToMoon() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result).containsExactly(
                tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void withTheSwitchOffNothingIsSentAndOnceItIsOnWhatWasKeptGoes() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(sync()).isEmpty();
        assertThat(placeSent()).isEqualTo(FAR_BACK);

        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_MOON);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    /** Going back to the start in Moon+ can be meant, so Grimmory's place doesn't replace it until someone says so or reads on here. */
    @Test
    void aSkippedStepBackInMoonIsOnlyOverwrittenByReadingOn() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(sync()).isEmpty();
        assertThat(placeSent()).isEqualTo(START);

        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_MOON);
        assertThat(placeSent()).isEqualTo(LATER);
    }

    @Test
    void goingBackFarInGrimmoryIsSent() {
        synced(PLACE);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(FAR_BACK);
    }

    /** The last character of a page is right before the first one of the next, and its CFI ends with that. */
    @Test
    void goingBackOnePageIsSent() {
        synced(PLACE);
        readPage(userId, page(LATER, EVEN_LATER), percent(EVEN_LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo(LATER);

        readPage(userId, page("15@0#33000", LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo("15@0#33000");
    }

    @Test
    void theStartOfABookThatMoonOnlyHasNotesForIsNotSent() {
        store.write("Ulysses.epub.an", new byte[0]);
        grimmoryIsAt(cfi(START), 0, SOON);
        link();

        assertThat(sync()).isEmpty();
        assertThat(store.find(POSITION)).isEmpty();
    }

    /** "Stay" in the reader's question. If Drive fails right then, the next sync still knows what was chosen. */
    @Test
    void stayingInGrimmorySendsItsPlaceAlthoughMoonsIsNewer() {
        synced(PLACE);
        moonIsAt(START, 0, TOMORROW);
        factory().store = new ChangingStore(() -> {
            throw new MoonStoreException(Problem.UNREACHABLE, "offline");
        });
        assertThat(controller.stayInGrimmory(bookId, bookFileId, START)).extracting(MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncResult.KEPT, MoonSyncResult.FAILED);
        factory().store = store;

        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_MOON);
        assertThat(placeSent()).isEqualTo(PLACE);
        assertThat(state().isOverwriteMoon()).isFalse();
        assertThat(sync()).isEmpty();
    }

    /** It saves the place it was opened at over the one that came from Moon+. */
    @Test
    void aReaderOpenedBeforeThePullDoesNotSendThePhoneBack() {
        grimmoryIsAt(page(CHAPTER_START, PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(page(CHAPTER_START, "15@0#20000"), percent("15@0#20000"), SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.STALE);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);

        grimmoryIsAt(page(PLACE, LATER), percent(LATER), LATER_ON);
        assertThat(syncOne().result()).as("a page turned").isEqualTo(MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    /** The reader opens a file where another one of the book is, if that was read last. */
    @Test
    void aReaderOpenedAtThePlaceOfAnotherFileBeforeThePullDoesNotSendThePhoneBack() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), "epubcfi(/6/8!/4/2)", percent("15@0#20000"), YESTERDAY.plusSeconds(60));
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(page(CHAPTER_START, "15@0#20000"), percent("15@0#20000"), SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.STALE);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    @Test
    void turningBackAPageInAReaderOpenedBeforeThePullIsSent() {
        grimmoryIsAt(page(PLACE, "15@0#28000"), percent("15@0#28000"), YESTERDAY);
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(page("15@0#22000", PLACE), percent(PLACE), SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo("15@0#22000");
    }

    @Test
    void aReaderOpenedBeforeSeveralPullsDoesNotSendThePhoneBackEither() {
        String old = page(CHAPTER_START, PLACE);
        grimmoryIsAt(old, percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 33.9, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(old, percent(PLACE), LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.STALE);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    /** With percentages alone, every place that was taken over would keep a page or two around it from being sent. */
    @Test
    void goingBackToWhereSeveralPullsAgoGrimmoryWasIsSent() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt("20@0#0", 60, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt("21@0#0", 70, SOON.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(cfi(PLACE), percent(PLACE), LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void aReaderOpenedBeforeThePullDoesNotWinOverWhatWasReadInMoonSince() {
        grimmoryIsAt(page(CHAPTER_START, PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 33.9, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        grimmoryIsAt(page(CHAPTER_START, "15@0#20000"), percent("15@0#20000"), LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    /** Without the exact place, Grimmory's reader can open a page near the one meant. Leaving that page is reading on. */
    @Test
    void afterAPercentageAloneThePageThatWasOpenedIsWhereReadingStarts() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        String opened = page(LATER, "15@0#39000");
        readPage(userId, opened, percent("15@0#39000"));
        assertThat(sync()).isEmpty();
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(sent().deviceId()).isEqualTo(PHONE);
        assertThat(sync()).isEmpty();

        readPage(userId, page("15@0#39000", "15@0#42000"), percent("15@0#42000"));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo("15@0#39000");
    }

    @Test
    void afterAPercentageAloneAPageTurnedRightAfterOpeningIsSent() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        readPage(userId, page(PLACE, "15@0#28000"), percent("15@0#28000"));
        readPage(userId, page("15@0#28000", "15@0#31000"), percent("15@0#31000"));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(placeSent()).isEqualTo("15@0#28000");
    }

    /** The phone goes back a bit; Grimmory's old page is further back than that, so nothing is lost by taking it over. */
    @Test
    void aReaderOpenedBeforeThePullDoesNotKeepAPositionAheadOfItsPage() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        moonIsAt("20@0#0", 60, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), SOON);
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
    }

    @Test
    void aReaderOpenedAtTheStartBeforeTheFirstPullDoesNotSendThePhoneBack() {
        synced(EVEN_LATER);
        grimmoryIsAt(FIRST_PAGE, 0.04f, SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    @Test
    void afterAResetWhatIsReadInMoonComes() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        synced(PLACE);
        signIn(userId, true);
        readingProgressService.resetProgress(List.of(bookId), ResetProgressType.BOOKLORE);
        assertThat(sync()).isEmpty();
        moonIsAt(LATER, 33.9, SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
    }

    /** The place that was added is where the book was before. */
    @Test
    void readingOnAfterTheExactPlaceWasAddedIsSent() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(page("15@0#27000", LATER), percent(LATER), SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED);
    }

    // ---- What can't be sent ----

    /** readsync writes the percentage alone, with Moon+'s old place ({@code test_moon_grimmory_progress_interop.py}). */
    @Test
    void neverSendsAPercentageAlone() throws IOException {
        synced(PLACE);
        byte[] before = store.read(POSITION).orElseThrow();
        grimmoryIsAt(null, 60, SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::grimmoryPercent)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE, 60f);

        grimmoryIsAt("epubcfi(/6/998!/4/2/1:0)", 61, SOON.plusSeconds(1));
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.UNRESOLVABLE);

        grimmoryIsAt(cfi(LATER), percent(LATER), SOON.plusSeconds(2));
        Files.writeString(file, "not a book");
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.UNRESOLVABLE);
        assertThat(store.read(POSITION)).hasValue(before);

        restoreBook();
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aPlaceThatCanBeAFewWordsOffIsSentAndSaidToBe() throws IOException {
        // The reader has other text than Moon+ for characters outside of ASCII.
        inAnotherEncoding();
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, MoonSyncNote.INEXACT);
        assertThat(placeSent()).isEqualTo(LATER);
    }

    private void inAnotherEncoding() throws IOException {
        try (FileSystem zip = FileSystems.newFileSystem(file); Stream<Path> files = Files.walk(zip.getPath("/"))) {
            for (Path page : files.filter(path -> path.toString().endsWith("html")).toList()) {
                String content = Files.readString(page);
                Files.writeString(page, content.replaceFirst("(?i)encoding=[\"']utf-8[\"']", "encoding=\"iso-8859-1\""));
            }
        }
    }

    @Test
    void saysWhyItCouldNotBeSentAndTriesAgain() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        factory().store = new ChangingStore(() -> {
            throw new MoonStoreException(Problem.READ_ONLY, "The test asked for it");
        });

        for (int i = 0; i < 2; i++) {
            assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem)
                    .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.READ_ONLY);
        }

        factory().store = store;
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aFileMoonCannotBeReadFromIsLeftAlone() {
        synced(PLACE);
        store.write(POSITION, "half a pos".getBytes(UTF_8));
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.UNREADABLE);
        assertThat(store.read(POSITION)).hasValue("half a pos".getBytes(UTF_8));
    }

    // ---- Moon+ writes, too ----

    @Test
    void aPositionThatArrivesRightBeforeTheWriteIsTakenOverInstead() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        factory().store = new ChangingStore(() -> moonIsAt(EVEN_LATER, 35.7, LATER_ON));

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void anOlderOneThatArrivesRightBeforeTheWriteIsOverwrittenAfterAnotherLook() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        factory().store = new ChangingStore(() -> moonIsAt(EVEN_LATER, 35.7, SOON));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result).containsExactly(
                tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(placeSent()).isEqualTo(LATER);
    }

    // ---- Books without a position in Moon+ ----

    @Test
    void makesThePositionFileOfABookMoonOnlyHasNotesFor() {
        store.write(NOTES, "not a notes file".getBytes(UTF_8));
        link();
        assertThat(sync()).as("nothing read in Grimmory").isEmpty();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(PLACE);
        assertThat(sync()).isEmpty();
    }

    @Test
    void leavesABookAloneThatIsGoneFromMoonsFolder() {
        synced(PLACE);
        store.remove(POSITION);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        assertThat(sync()).isEmpty();
        assertThat(store.list()).isEmpty();
    }

    // ---- The device ID ----

    @Test
    void grimmorysOwnDeviceIdStaysTheSame() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        syncOne();
        String device = sent().deviceId();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
        syncOne();

        assertThat(sent().deviceId()).isEqualTo(device);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    @Test
    void borrowsTheDeviceIdMoonWroteLastInTheBook() {
        borrow();
        synced(PLACE);
        store.write("Other.epub.po", "42*1@0#5:1.0%".getBytes(UTF_8));
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        syncOne();

        assertThat(sent().deviceId()).isEqualTo(PHONE);
        assertThat(placeSent()).isEqualTo(LATER);
    }

    /** readsync: {@code test_moon_grimmory_progress_interop.py}, the device ID comes from the latest position of any book. */
    @Test
    void borrowsTheDeviceIdOfTheNewestPositionWhenTheBookHasNone() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        syncOne();
        String own = sent().deviceId();
        borrow();
        store.write("Old.epub.po", "41*1@0#5:1.0%".getBytes(UTF_8));
        drive.advance(Duration.ofMinutes(1));
        store.write("New.pdf.po", "42*3:1.0%".getBytes(UTF_8));
        drive.advance(Duration.ofMinutes(1));
        store.write("Sent.epub.po", (own + "*1@0#5:1.0%").getBytes(UTF_8));
        store.write("Broken.epub.po", "?".getBytes(UTF_8));
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);

        syncOne();

        assertThat(sent().deviceId()).isEqualTo("42");
    }

    @Test
    void sendsNothingWithoutADeviceIdToBorrow() {
        borrow();
        store.write(NOTES, "not a notes file".getBytes(UTF_8));
        link();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.NO_DEVICE_ID);
        assertThat(store.find(POSITION)).isEmpty();
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldSendAndTheRealRunSendsIt() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();

        for (int i = 0; i < 2; i++) {
            assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::moonPlace, MoonSyncHistoryEntry::dryRun)
                    .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER, FAR_BACK, true),
                            tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, PLACE, true));
        }
        assertThat(moonSync.historyOf(bookId, null).entries()).as("the same results, once").hasSize(2);
        assertThat(placeSent()).isEqualTo(FAR_BACK);
        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(appSettingsRepository.findByName(MoonDeviceId.NAME)).isNull();

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(sync()).hasSize(2);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void aDryRunLeavesWhatIsKnownAsItIs() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncDirection.TO_MOON, true);
        assertThat(state().getMoonModifiedAt()).isBefore(SOON);
        assertThat(state().getGrimmoryPosition()).isEqualTo(cfi(PLACE));
    }

    // ---- After reading ----

    @Test
    void sendsTheLastPageTwoMinutesAfterItWasRead() {
        synced(PLACE);
        ScheduledFuture<?> first = mock(ScheduledFuture.class);
        doReturn(first).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        read(userId, LATER);
        verify(first, never()).cancel(false);
        read(userId, EVEN_LATER);
        verify(first).cancel(false);
        assertThat(sent().deviceId()).as("not yet").isEqualTo(PHONE);

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(placeSent()).isEqualTo(EVEN_LATER);
        assertThat(sent().deviceId()).isNotEqualTo(PHONE);
    }

    @Test
    void theEndOfASessionBringsItForward() {
        synced(PLACE);
        read(userId, LATER);
        endSession(userId);
        // The reader sends both at once.
        read(userId, EVEN_LATER);

        runPlanned(MoonReadingListener.AFTER_SESSION);

        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    /** The reader saves the page when it opens the book, which is later than anything Moon+ wrote. */
    @Test
    void onlyOpeningABookThatWasNeverSyncedSendsNothing() {
        String page = page(CHAPTER_START, PLACE);
        grimmoryIsAt(page, percent(PLACE), YESTERDAY.minus(Duration.ofDays(9)));
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        link();
        readPage(userId, page, percent(PLACE));
        // Opened in a wider window.
        readPage(userId, page(CHAPTER_START, LATER), percent(LATER));
        endSession(userId);
        runPlanned(MoonReadingListener.AFTER_SESSION);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
        assertThat(historyRepository.findAll()).isEmpty();

        readPage(userId, page(PLACE, LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).as("a page turned").isEqualTo(PLACE);
    }

    /** The reader only saves which file it shows. */
    @Test
    void onlyOpeningABookWithAFixedLayoutSendsNothing() {
        synced(PLACE);
        moonIsAt("16@0#0", 40, NOW.plusMillis(1));
        readPage(userId, "epubcfi(/6/32)", 33);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo("16@0#0");

        readPage(userId, "epubcfi(/6/36)", 45);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).as("a page turned").startsWith("17@0#");
    }

    @Test
    void aFirstPageKnownOnlyAsAPercentageDoesNotWinOnTheFirstSync() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        grimmoryIsAt(null, 0.2f, NOW);
        link();

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
    }

    /** All of the text is in the first file then, so a CFI that leads to no certain place in there says nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"p[174]/text().35", "p[174]", "p[174].0"})
    void aPlaceFromKoreaderInABookWithOneFileWinsOnTheFirstSyncIfItIsNewer(String paragraph) throws IOException {
        inOneFile();
        moonIsAt("0@0#100", 5.8, YESTERDAY);
        link();
        inKoreader("/body/DocFragment[1]/body/div/" + paragraph, 0.6f);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(progress().getProgressPercent()).isEqualTo(60f);
    }

    @Test
    void aLargePictureInABookWithOneFileWinsOnTheFirstSyncIfItIsNewer() throws IOException {
        inOneFile();
        moonIsAt("0@0#100", 5.8, YESTERDAY);
        link();
        grimmoryIsAt("epubcfi(/6/2!/4)", 60, NOW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
    }

    /** Only the longest chapter stays in the reading order. */
    private void inOneFile() throws IOException {
        try (FileSystem zip = FileSystems.newFileSystem(file); Stream<Path> files = Files.walk(zip.getPath("/"))) {
            Path opf = files.filter(path -> path.toString().endsWith(".opf")).findFirst().orElseThrow();
            Files.writeString(opf, Files.readString(opf).replaceAll("<itemref (?![^>]*chapter-12)[^>]*/>", ""));
        }
    }

    /** Kobo's place is a whole percentage. */
    @Test
    void onlyOpeningABookThatWasReadOnAKoboSendsNothing() {
        grimmoryIsAt(null, 34, YESTERDAY.minus(Duration.ofDays(9)));
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        link();
        readPage(userId, page(LATER, "15@0#39000"), percent("15@0#39000"));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(placeSent()).isEqualTo(EVEN_LATER);
        assertThat(historyRepository.findAll()).isEmpty();
    }

    /** Grimmory's KOReader sync often finds another paragraph than KOReader was at. */
    @ParameterizedTest
    @ValueSource(strings = {"p[174]/text().35", "p[174]", "p[174].0"})
    void whatIsReadInKoreaderIsNotSent(String paragraph) {
        synced(PLACE);
        clearInvocations(taskScheduler);
        inKoreader("/body/DocFragment[16]/body/div/" + paragraph, 0.4f);
        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
        assertThat(progress().getPositionData()).as("an element").matches("epubcfi\\(/6/32!.*/\\d*[02468](:35)?\\)");

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    /** It can't open most of these places, and shows the start of the chapter. */
    @ParameterizedTest
    @ValueSource(strings = {"p[174]/text().35", "p[174]", "p[174].0"})
    void onlyOpeningTheReaderAfterKoreaderSendsNothing(String paragraph) {
        synced(PLACE);
        inKoreader("/body/DocFragment[16]/body/div/" + paragraph, 0.4f);
        readPage(userId, page(CHAPTER_START, "15@0#2000"), percent("15@0#2000"));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo(PLACE);

        read(userId, LATER);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).as("read on").isEqualTo(LATER);
    }

    /** The reader opens every file of a book where the one read last is. */
    @Test
    void onlyOpeningAFileAfterReadingAnotherSendsNothing() {
        synced(PLACE);
        long other = addAnotherFile(BookFileType.MOBI);
        readPage(userId, other, cfi(LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        readPage(userId, page("15@0#33000", EVEN_LATER), percent(EVEN_LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(sent().deviceId()).isEqualTo(PHONE);

        read(userId, EVEN_LATER);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).as("a page turned").isEqualTo(EVEN_LATER);
    }

    @Test
    void onlyOpeningAFileForTheFirstTimeAfterReadingAnotherSendsNothing() {
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();
        long other = addAnotherFile(BookFileType.MOBI);
        // Leads nowhere in this file.
        readPage(userId, other, cfi(LATER).replaceFirst("!.*", "!/4/9998/1:0)"), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        readPage(userId, page(CHAPTER_START, "15@0#2000"), percent("15@0#2000"));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo(FAR_BACK);

        read(userId, PLACE);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void readingAnotherFileOfTheBookSendsNothing() {
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        link();
        long other = addAnotherFile(BookFileType.EPUB);
        readPage(userId, other, cfi(LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(placeSent()).isEqualTo(FAR_BACK);
    }

    /** The others are what the reader saves for a cover that is all there is on the page, or larger than the window. */
    @ParameterizedTest
    @ValueSource(strings = {FIRST_PAGE, "epubcfi(/6/2!/4/2[titlepage])", "epubcfi(/6/2!/4)"})
    void onlyOpeningABookForTheFirstTimeSendsNothing(String firstPage) {
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        link();
        readPage(userId, firstPage, 0.04f);
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(placeSent()).isEqualTo(EVEN_LATER);
        assertThat(historyRepository.findAll()).isEmpty();
        assertThat(syncOne()).as("Sync now").extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED);
        assertThat(placeSent()).isEqualTo(EVEN_LATER);
    }

    @Test
    void whatIsReadAfterOpeningABookForTheFirstTimeIsSent() {
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();
        readPage(userId, FIRST_PAGE, 0.04f);
        read(userId, PLACE);
        endSession(userId);
        runPlanned(MoonReadingListener.AFTER_SESSION);

        assertThat(placeSent()).isEqualTo(PLACE);
    }

    @Test
    void whatSomeoneElseReadsIsNotSent() {
        synced(PLACE);
        read(otherUserId, LATER);

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(sent().deviceId()).isEqualTo(PHONE);
    }

    @Test
    void afterReadingDriveIsLeftAloneWhenNothingIsSentToMoon() {
        synced(PLACE);
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        read(userId, LATER);
        int opened = factory().opened;

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(factory().opened).isEqualTo(opened);
    }

    @Test
    void takingOverMoonsPositionPlansNothing() {
        synced(PLACE);

        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void neverSendsForABookTheLinkedUserCannotOpen() {
        synced(PLACE);
        read(userId, LATER);
        transactionTemplate.executeWithoutResult(_ -> userRepository.findById(userId).orElseThrow().getLibraries().clear());

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(sent().deviceId()).isEqualTo(PHONE);
    }

    // ---- The upgrade ----

    /** V153 finds out from the history why Grimmory's position was kept. */
    @Test
    void whatWasKeptBeforeTheUpgradeGoesToMoonOnlyWhenItWasNewer() throws IOException {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        transactionTemplate.executeWithoutResult(_ -> state().setOverwriteMoon(false));
        migrate();
        assertThat(state().isOverwriteMoon()).isTrue();

        transactionTemplate.executeWithoutResult(_ -> state().setOverwriteMoon(false));
        moonIsAt(START, 0, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        migrate();
        assertThat(state().isOverwriteMoon()).isFalse();
    }

    // ---- Steps ----

    /** Something happens in Moon+'s folder right before the first write. */
    private final class ChangingStore implements MoonStore {

        private Runnable meanwhile;

        ChangingStore(Runnable meanwhile) {
            this.meanwhile = meanwhile;
        }

        @Override
        public List<MoonFile> list() {
            return store.list();
        }

        @Override
        public Optional<MoonFile> find(String name) {
            return store.find(name);
        }

        @Override
        public Optional<byte[]> read(String name) {
            return store.read(name);
        }

        @Override
        public MoonFile write(String name, byte[] content) {
            return store.write(name, content);
        }

        @Override
        public Optional<MoonFile> writeIfUnchanged(String name, byte[] content, Optional<MoonFile> lastSeen) {
            meanwhile.run();
            meanwhile = () -> { };
            return store.writeIfUnchanged(name, content, lastSeen);
        }
    }

    private EmulatedMoonReader phoneAt(String place) {
        MoonPosition.Epub position = (MoonPosition.Epub) MoonPosition.parse(PHONE + "*" + place + ":33.8%");
        EmulatedMoonReader phone = new EmulatedMoonReader(store, drive, PHONE, MoonSettings.likeThePhone());
        phone.open(ON_PHONE);
        phone.readTo(MoonPage.of(position.chapter(), position.split(), position.offset(), position.percent()));
        phone.close();
        return phone;
    }

    private void borrow() {
        settings.getProgress().setDeviceId(DeviceId.BORROWED);
        saveSettings();
    }

    private MoonSyncHistoryEntry syncOne() {
        List<MoonSyncHistoryEntry> entries = sync();
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    /** Moon+'s file as it is now, whoever wrote it. */
    private MoonPosition.Epub sent() {
        return (MoonPosition.Epub) MoonPosition.parse(new String(store.read(POSITION).orElseThrow(), UTF_8));
    }

    private String placeSent() {
        MoonPosition.Epub sent = sent();
        return sent.chapter() + "@" + sent.split() + "#" + sent.offset();
    }

    private static String cutOff(float percent) {
        String text = Float.toString(percent);
        return text.substring(0, text.indexOf('.') + 2);
    }

    private void read(long readerId, String place) {
        readPage(readerId, cfi(place), percent(place));
    }

    private void readPage(long readerId, String page, float percent) {
        readPage(readerId, bookFileId, page, percent);
    }

    /** As Grimmory's reader does. */
    private void readPage(long readerId, long fileId, String page, float percent) {
        signIn(readerId, false);
        ReadProgressRequest request = new ReadProgressRequest();
        request.setBookId(bookId);
        request.setFileProgress(new BookFileProgress(fileId, page, null, percent, null, null));
        readingProgressService.updateReadProgress(request);
        signIn(userId, false);
    }

    private void inKoreader(String pointer, float share) {
        KoreaderUserDetails device = new KoreaderUserDetails("pulling", "-", true, userId, List.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(device, null, List.of()));
        koreaderService.saveProgress("hash", KoreaderProgress.builder().document("hash").progress(pointer).percentage(share).device("KOReader").device_id("1").build());
        signIn(userId, false);
    }

    private void endSession(long readerId) {
        signIn(readerId, false);
        ReadingSessionRequest request = new ReadingSessionRequest();
        request.setBookId(bookId);
        request.setBookType(BookFileType.EPUB);
        request.setStartTime(Instant.now().minusSeconds(60));
        request.setEndTime(Instant.now());
        request.setDurationSeconds(60);
        sessionService.recordSession(request);
        signIn(userId, false);
    }

    /** Runs what was planned last, which has to be after this long, with nobody logged in. */
    private void runPlanned(Duration after) {
        ArgumentCaptor<Runnable> run = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
        verify(taskScheduler, atLeastOnce()).schedule(run.capture(), at.capture());
        assertThat(Duration.between(Instant.now(), at.getValue())).isCloseTo(after, Duration.ofSeconds(4));
        SecurityContextHolder.clearContext();
        run.getValue().run();
        signIn(userId, false);
    }

    /** V154 asks about what was left alone before it. */
    @Test
    void whatWasLeftAloneBeforeTheUpgradeIsUpForDecision() throws IOException {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        MoonSyncHistoryEntry skipped = pullOne();
        transactionTemplate.executeWithoutResult(_ -> state().setSkippedPlace(null));

        migrate("V154__Let_moon_sync_be_decided_and_undone.sql");

        assertThat(controller.getBookChoices(bookId).skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped.id());
        assertThat(controller.useMoon(bookId, skipped.id())).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        migrate("V154__Let_moon_sync_be_decided_and_undone.sql");
        assertThat(controller.getBookChoices(bookId).skipped()).isEmpty();
    }

    private void migrate() throws IOException {
        migrate("V153__Add_overwrite_moon_to_moon_sync_state.sql");
    }

    /** Runs the migration's own SQL, which only a native query can. */
    private void migrate(String name) throws IOException {
        String update;
        try (InputStream migration = getClass().getResourceAsStream("/db/migration/" + name)) {
            String text = new String(migration.readAllBytes(), UTF_8);
            update = text.substring(text.indexOf("UPDATE"), text.lastIndexOf(';'));
        }
        transactionTemplate.executeWithoutResult(_ -> em.createNativeQuery(update).executeUpdate());
    }
}
