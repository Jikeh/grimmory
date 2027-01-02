package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonSyncAllRun;
import org.booklore.model.dto.moonsync.MoonSyncFailure;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.dto.moonsync.MoonSyncWarnings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Syncing every linked book, because an admin asks for it, sync is turned on, or the background sync is due; and who hears of failures. */
@DatabaseTest
class MoonSyncAllDatabaseTest extends MoonSyncDatabaseTest {

    private static final String POSITION = "Ulysses.epub.po";
    private static final String OTHER = "Another copy.epub";
    private static final Instant AN_HOUR_AGO = NOW.minus(Duration.ofHours(1));

    @Autowired
    private MoonSyncAll syncAll;

    private long otherBookId;
    private long otherFileId;

    @BeforeEach
    void anotherBook() throws IOException {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        Files.copy(file, directory.resolve(OTHER));
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = em.find(LibraryEntity.class, libraryId);
            BookEntity book = BookEntity.builder().library(library).libraryPath(em.find(BookEntity.class, bookId).getLibraryPath())
                    .addedOn(Instant.now()).deleted(false).bookFiles(new HashSet<>()).build();
            em.persist(book);
            em.persist(BookMetadataEntity.builder().book(book).bookId(book.getId()).title("Another copy").build());
            BookFileEntity bookFile = BookFileEntity.builder().book(book).fileName(OTHER).fileSubPath("").isBookFormat(true)
                    .bookType(BookFileType.EPUB).fileSizeKb(0L).initialHash("copy").currentHash("copy").addedOn(Instant.now()).build();
            em.persist(bookFile);
            otherBookId = book.getId();
            otherFileId = bookFile.getId();
        });
    }

    // ---- Sync all ----

    @Test
    void linksNewBooksAndSyncsEachBothWays() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), AN_HOUR_AGO);
        moonIsAt(OTHER, EVEN_LATER, 35.7, SOON);

        MoonSyncAllRun run = syncAll();

        assertThat(run).extracting(MoonSyncAllRun::running, MoonSyncAllRun::done, MoonSyncAllRun::total, MoonSyncAllRun::failed, MoonSyncAllRun::problem)
                .containsExactly(false, 2, 2, 0, null);
        assertThat(new String(store.read(POSITION).orElseThrow(), UTF_8)).contains("*" + LATER + ":");
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId).orElseThrow().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void onlyAdminsSyncAll() {
        signIn(userId, false);

        assertThatThrownBy(() -> controller.syncAll()).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.getSyncAll()).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void leavesBooksAloneThatTheLinkedUserCannotOpen() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity secret = LibraryEntity.builder().name("Not for everyone").icon("book").watch(false).build();
            em.persist(secret);
            em.find(BookEntity.class, otherBookId).setLibrary(secret);
        });
        try {
            syncAll();

            assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isPresent();
            assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId)).isEmpty();
        } finally {
            transactionTemplate.executeWithoutResult(_ -> {
                BookEntity book = em.find(BookEntity.class, otherBookId);
                LibraryEntity secret = book.getLibrary();
                book.setLibrary(em.find(LibraryEntity.class, libraryId));
                em.flush();
                em.remove(secret);
            });
        }
    }

    @Test
    void aBookThatFailsStopsNoOther() {
        moonIsAt(OTHER, PLACE, 33.8, NOW);
        store.write(POSITION, "half a pos".getBytes(UTF_8));

        assertThat(syncAll()).extracting(MoonSyncAllRun::done, MoonSyncAllRun::total, MoonSyncAllRun::failed).containsExactly(2, 2, 1);

        assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId)).isPresent();
        assertThat(warnings().books()).extracting(MoonSyncWarning::bookId, MoonSyncWarning::kind)
                .containsExactly(tuple(bookId, MoonWarningKind.PULL_FAILED));
        verify(messaging, never()).convertAndSendToUser(any(), eq(Topic.MOON_SYNC_FAILED.getPath()), any(Object.class));
    }

    @Test
    void whatKeepsEveryBookFromSyncingEndsItAtOnce() {
        synced(PLACE);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        MoonStore failing = spy(store);
        doThrow(new MoonStoreException(Problem.RATE_LIMITED, "The test asked for it")).when(failing).find(any());
        factory().store = failing;

        assertThat(syncAll()).extracting(MoonSyncAllRun::running, MoonSyncAllRun::done, MoonSyncAllRun::total, MoonSyncAllRun::problem)
                .containsExactly(false, 1, 2, Problem.RATE_LIMITED);

        assertThat(warnings().general()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.FOLDER_UNAVAILABLE, Problem.RATE_LIMITED));
        assertThat(warnings().books()).as("only the one that was tried").hasSize(1);

        factory().store = store;
        syncAll();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void saysThatTheFolderCannotBeListed() {
        factory().failure = Problem.FOLDER_NOT_SHARED;

        assertThat(syncAll()).extracting(MoonSyncAllRun::running, MoonSyncAllRun::total, MoonSyncAllRun::problem)
                .containsExactly(false, 0, Problem.FOLDER_NOT_SHARED);

        assertThat(warnings().general()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.FOLDER_UNAVAILABLE);
    }

    @Test
    void whatNobodyExpectedIsAWarningUntilItWorksAgain() {
        synced(PLACE);
        MoonStore broken = spy(store);
        when(broken.list()).thenThrow(new IllegalStateException("The test asked for it"));
        factory().store = broken;

        assertThat(syncAll()).extracting(MoonSyncAllRun::running, MoonSyncAllRun::unexpected).containsExactly(false, true);
        assertThat(warnings().general()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.SYNC_ALL_FAILED, null));
        pull();
        assertThat(warnings().general()).as("one book works, but not all").hasSize(1);

        factory().store = store;
        syncAll();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void endsWhenSyncIsTurnedOff() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        MoonStore turnedOffMeanwhile = spy(store);
        when(turnedOffMeanwhile.find(any())).thenAnswer(call -> {
            settings.getConnection().setEnabled(false);
            saveSettings();
            return call.callRealMethod();
        });
        factory().store = turnedOffMeanwhile;

        assertThat(syncAll().done()).isEqualTo(1);
    }

    /** Reviewed: it went on without syncing anything, and called that done. */
    @Test
    void endsWhenProgressIsTurnedOff() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        MoonStore turnedOffMeanwhile = spy(store);
        when(turnedOffMeanwhile.find(any())).thenAnswer(call -> {
            settings.getProgress().setEnabled(false);
            saveSettings();
            return call.callRealMethod();
        });
        factory().store = turnedOffMeanwhile;

        assertThat(syncAll()).extracting(MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(1, 2);
    }

    @Test
    void doesNothingWhileSyncIsOff() {
        settings.getConnection().setEnabled(false);
        saveSettings();
        int opened = factory().opened;
        signIn(userId, true);

        assertThat(controller.syncAll()).isEqualTo(MoonSyncAllRun.NONE);

        assertThat(factory().opened).isEqualTo(opened);
    }

    /** Reviewed: they were counted as synced. */
    @Test
    void booksThatCannotBeSyncedAreNotCounted() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        transactionTemplate.executeWithoutResult(_ -> em.find(BookEntity.class, otherBookId).setDeleted(true));

        assertThat(syncAll()).extracting(MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(1, 1);
    }

    // ---- Places that nobody read ----

    /** Reviewed: the phone's newer place was written over. The reader saves its page when it opens, at that time. */
    @Test
    void aBookThatWasOnlyOpenedBeforeItsFirstSyncIsLeftToWhoeverReadsOn() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY.minus(Duration.ofDays(9)));
        moonIsAt(LATER, 34.3, YESTERDAY);
        link();
        open(bookFileId, PLACE);

        syncAll();
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(moonSync.historyOf(bookId, null).entries()).isEmpty();

        moonIsAt(EVEN_LATER, 35.7, TOMORROW);
        syncAll();
        assertThat(controller.getBookChoices(bookId).skipped()).as("read on the phone since").extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APART);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void thePlaceOfAnotherFileOfTheBookIsNotSent() {
        synced(PLACE);
        open(addAnotherFile(BookFileType.MOBI), LATER);
        open(bookFileId, LATER);

        syncAll();
        assertThat(placeInMoon()).isEqualTo(PLACE);

        open(bookFileId, EVEN_LATER);
        assertThat(placeInMoon()).as("a page turned").isEqualTo(EVEN_LATER);
    }

    /** The sync that is planned after reading knows whether it was only opened. */
    @Test
    void aPlaceThatWasSavedJustNowIsLeftToTheSyncAfterReading() {
        synced(PLACE);
        planSyncs();
        readPage(userId, bookFileId, cfi(LATER), percent(LATER));

        syncAll();
        assertThat(placeInMoon()).isEqualTo(PLACE);

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeInMoon()).isEqualTo(LATER);
    }

    /** Reviewed: the book's page asked about the phone's old place then, although someone had read on here. */
    @Test
    void whatWasReadJustNowSettlesAnOldPlaceOfThePhonesAfterwards() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY.minusSeconds(60));
        pullOne();
        moonIsAt(PLACE, 33.8, YESTERDAY);
        planSyncs();
        readPage(userId, bookFileId, cfi(LATER), percent(LATER));

        syncAll();
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void aPlaceThatCouldNotBeSentIsSentAlsoWhenTheBookWasOpenedThereSince() {
        synced(PLACE);
        store.readOnly = true;
        open(bookFileId, LATER);
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.PUSH_FAILED);
        open(bookFileId, LATER);
        store.readOnly = false;
        savedLongAgo();

        syncAll();

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: opening the book again made the older place here look like the newer one, and the phone's was written over. */
    @Test
    void aPlaceThatCouldNotBeSentDoesNotWinByBeingOpenedAgain() {
        synced(PLACE);
        store.readOnly = true;
        open(bookFileId, LATER);
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        open(bookFileId, LATER);
        store.readOnly = false;

        syncAll();
        syncAll();

        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(warnings().books()).as("still not sent").extracting(MoonSyncWarning::kind).contains(MoonWarningKind.PUSH_FAILED);
        assertThat(sync()).as("unless asked").extracting(MoonSyncHistoryEntry::direction).contains(MoonSyncDirection.TO_MOON);
    }

    /** Reviewed: the same with a place where the phone was before, which is asked about otherwise. */
    @Test
    void norWhenThePhoneWentBackToWhereItWasBefore() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY.minusSeconds(60));
        pullOne();
        savedLongAgo();
        store.readOnly = true;
        open(bookFileId, LATER);
        moonIsAt(PLACE, 33.8, YESTERDAY);
        open(bookFileId, LATER);
        store.readOnly = false;

        syncAll();
        syncAll();

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result)
                .contains(tuple(MoonWarningKind.POSITION_SKIPPED, MoonSyncResult.STALE));
    }

    @Test
    void thePlaceOfAnotherFileIsNotSentInsteadOfOneThatCouldNotBeSent() {
        synced(PLACE);
        store.readOnly = true;
        open(bookFileId, LATER);
        open(addAnotherFile(BookFileType.MOBI), EVEN_LATER);
        open(bookFileId, EVEN_LATER);
        store.readOnly = false;

        syncAll();

        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    /** Reviewed: it only got one when it wasn't opened again before. */
    @Test
    void aBookThatGotNoFileForLackOfASpareOneGetsItAlsoWhenItWasOpenedSince() {
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        store.spareFiles = 0;
        planSyncs();
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(userId, bookFileId, cfi(LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        open(bookFileId, LATER);
        assertThat(store.list()).isEmpty();

        store.spareFiles = 1;
        syncAll();

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: it was taken for a place that was only opened, whatever someone chose since. */
    @Test
    void aPlaceThatSomeoneWentBackToIsSentAlthoughItWasOnlyOpenedOnce() {
        synced(PLACE);
        open(bookFileId, PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        factory().failure = Problem.UNREACHABLE;
        controller.undo(bookId, controller.getBookChoices(bookId).undoable().getFirst().id());
        factory().failure = null;
        savedLongAgo();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).contains(MoonWarningKind.PUSH_FAILED);

        syncAll();

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: without sending, nothing was known about opening. */
    @Test
    void aPlaceThatWasOnlyOpenedDoesNotWinEitherWhenNothingIsSent() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        open(addAnotherFile(BookFileType.MOBI), EVEN_LATER);
        moonIsAt(LATER, 34.3, YESTERDAY);
        int opened = factory().opened;
        open(bookFileId, EVEN_LATER);
        assertThat(factory().opened).as("Drive is left alone").isEqualTo(opened);
        long entries = historyRepository.count();

        syncAll();
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        syncAll();

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(historyRepository.count()).as("nothing decided").isEqualTo(entries);
    }

    // ---- In the background ----

    @Test
    void theBackgroundSyncRunsWhenItIsDueAndOnlyWhenItIsOn() {
        Instant start = Instant.now().plus(Duration.ofDays(30));
        moonIsAt(PLACE, 33.8, NOW);
        syncAll.sweepIfDue(start);
        waitUntilDone();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).as("off").isEmpty();

        settings.getRunning().setSweepEnabled(true);
        settings.getRunning().setSweepIntervalMinutes(30);
        saveSettings();
        SecurityContextHolder.clearContext();
        syncAll.sweepIfDue(start);
        waitUntilDone();
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));

        moonIsAt(LATER, 34.3, SOON);
        syncAll.sweepIfDue(start.plus(Duration.ofMinutes(29)));
        waitUntilDone();
        assertThat(progress().getPositionData()).as("not yet").isEqualTo(cfi(PLACE));

        syncAll.sweepIfDue(start.plus(Duration.ofMinutes(30)));
        waitUntilDone();
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
    }

    @Test
    void inADryRunItOnlySaysWhatItWouldDo() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);

        assertThat(syncAll().dryRun()).isTrue();

        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun)
                .containsExactly(tuple(MoonSyncResult.APPLIED, true));

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(syncAll().dryRun()).isFalse();
    }

    @Test
    void aRunIsOnlyCalledADryRunIfItWasOneForEveryBook() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();

        assertThat(dryRunOnceMoonIsAsked(MoonStore::list, true)).as("turned on before the first book")
                .extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done).containsExactly(true, 2);
        assertThat(dryRunOnceMoonIsAsked(moon -> moon.find(any()), true)).as("turned on during the first book")
                .extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done).containsExactly(false, 2);
    }

    /** Reviewed: it went on for real, and nobody had been asked. */
    @Test
    void aDryRunEndsWhenThatIsTurnedOff() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();

        assertThat(dryRunOnceMoonIsAsked(MoonStore::list, false)).as("before the first book")
                .extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(true, 0, 2);
        assertThat(dryRunOnceMoonIsAsked(moon -> moon.find(any()), false)).as("during the first book")
                .extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(true, 1, 2);

        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId)).isEmpty();
    }

    /** Settings are read from a cache, which has them before it is certain that they are stored. */
    @Test
    void aDryRunGoesOnUnlessItIsReadAsTurnedOffAlsoWhenStoringThatFails() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        settings.getRunning().setDryRun(true);
        saveSettings();

        assertThat(syncAllWhile(moon -> moon.find(any()), () -> failToStore(() -> {}))).extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done).containsExactly(true, 2);
        assertThat(syncAllWhile(moon -> moon.find(any()), () -> failToStore(() -> {
            settings.getRunning().setDryRun(false);
            saveSettings();
        }))).extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done).containsExactly(true, 1);
    }

    private void failToStore(Runnable first) {
        assertThatThrownBy(() -> syncAll.stopAndStore(() -> {
            first.run();
            throw new IllegalStateException("The test asked for it");
        })).isInstanceOf(IllegalStateException.class);
    }

    /** Reviewed: it went on with what was only to be tried in a dry run. */
    @Test
    void aRunEndsAlsoWhenDryRunWasOnlyOnInBetween() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(OTHER, PLACE, 33.8, NOW);
        link();
        syncAll();
        grimmoryIsAt(cfi(LATER), percent(LATER), AN_HOUR_AGO);
        moonIsAt(OTHER, LATER, 34.3, SOON);

        MoonSyncAllRun run = syncAllWhile(moon -> moon.find(any()), () -> {
            settings.getRunning().setDryRun(true);
            settings.getProgress().getExactToMoon().setEpub(true);
            saveAsAdmin();
            settings.getRunning().setDryRun(false);
            saveAsAdmin();
        });

        assertThat(run).extracting(MoonSyncAllRun::running, MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(false, 1, 2);
        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    /** It would have been taken for the one that is asked for. */
    @Test
    void aRunForRealDoesNotCountADryRunUnderWayAsItself() {
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        link();
        settings.getRunning().setDryRun(true);
        saveSettings();

        assertThat(syncAllWhile(moon -> moon.find(any()), () -> {
            settings.getRunning().setDryRun(false);
            saveAsAdmin();
            syncAll.start();
        })).extracting(MoonSyncAllRun::dryRun, MoonSyncAllRun::done, MoonSyncAllRun::total).containsExactly(false, 2, 2);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId)).isPresent();
    }

    /** Syncs all books, and flips the switch the moment that Grimmory first asks Moon+'s folder for something. */
    private MoonSyncAllRun dryRunOnceMoonIsAsked(Function<MoonStore, Object> question, boolean dryRun) {
        settings.getRunning().setDryRun(!dryRun);
        saveSettings();
        return syncAllWhile(question, () -> {
            settings.getRunning().setDryRun(dryRun);
            saveAsAdmin();
        });
    }

    /** @param meanwhile what an admin does the moment that Grimmory first asks Moon+'s folder for something */
    private MoonSyncAllRun syncAllWhile(Function<MoonStore, Object> question, Runnable meanwhile) {
        MoonStore interrupted = spy(store);
        AtomicBoolean done = new AtomicBoolean();
        when(question.apply(interrupted)).thenAnswer(call -> {
            if (done.compareAndSet(false, true)) {
                meanwhile.run();
            }
            return call.callRealMethod();
        });
        factory().store = interrupted;
        try {
            return syncAll();
        } finally {
            factory().store = store;
        }
    }

    /** As in the settings, which does more than {@link #saveSettings()}. */
    private void saveAsAdmin() {
        signIn(userId, true);
        moonSync.saveSettings(settings, false);
        SecurityContextHolder.clearContext();
    }

    @Test
    void turningProgressOnSyncsEachBookOnce() {
        settings.getProgress().setEnabled(false);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        moonIsAt(OTHER, LATER, 34.3, NOW);
        signIn(userId, true);

        settings.getProgress().setEnabled(true);
        moonSync.saveSettings(settings, false);
        waitUntilDone();

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, otherFileId)).isPresent();
    }

    /** Reviewed: the run under way had found nothing to sync, and nothing followed. */
    @Test
    void turningProgressOnWhileBooksAreLinkedSyncsThemAllTheSame() {
        settings.getProgress().setEnabled(false);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        MoonStore turnedOnMeanwhile = spy(store);
        when(turnedOnMeanwhile.list()).thenAnswer(call -> {
            settings.getProgress().setEnabled(true);
            saveSettings();
            return call.callRealMethod();
        });
        factory().store = turnedOnMeanwhile;

        assertThat(syncAll().total()).isEqualTo(1);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    // ---- Who hears of a failure at once ----

    @Test
    void whoeverStartedASyncIsToldThatItFailed() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;

        pull();
        assertThat(toldThatItFailed("pulling")).isEqualTo(
                new MoonSyncFailure("Ulysses", MoonSyncKind.PROGRESS, MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.FAILED, Problem.UNREACHABLE, "Ulysses.epub"));

        signIn(otherUserId, true);
        sync();
        assertThat(toldThatItFailed("not pulling").problem()).isEqualTo(Problem.UNREACHABLE);
    }

    @Test
    void whoeverOpensTheReaderIsTold() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;

        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi(PLACE), null, percent(PLACE), false))).isEmpty();

        assertThat(toldThatItFailed("pulling").direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);
    }

    /** Nobody is logged in then. */
    @Test
    void whoeverReadIsToldThatTheirPlaceWasNotSent() {
        synced(PLACE);
        planSyncs();
        readPage(userId, bookFileId, cfi(LATER), percent(LATER));
        store.readOnly = true;

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(toldThatItFailed("pulling")).isEqualTo(
                new MoonSyncFailure("Ulysses", MoonSyncKind.PROGRESS, MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.READ_ONLY, "Ulysses.epub"));
    }

    /** It isn't linked yet, so it has no history. */
    @Test
    void whoeverReadIsToldThatTheBookWasNotStarted() {
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        planSyncs();
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(userId, bookFileId, cfi(LATER), percent(LATER));
        factory().failure = Problem.UNREACHABLE;

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(toldThatItFailed("pulling")).isEqualTo(
                new MoonSyncFailure("Ulysses.epub", MoonSyncKind.PROGRESS, MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.UNREACHABLE, "Ulysses.epub"));
        assertThat(warnings().general()).extracting(MoonSyncWarning::problem).containsExactly(Problem.UNREACHABLE);
    }

    @Test
    void nobodyIsToldOfWhatWasOnlyDecided() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        verify(messaging, never()).convertAndSendToUser(any(), eq(Topic.MOON_SYNC_FAILED.getPath()), any(Object.class));
    }

    // ---- Steps ----

    /** Opens a file at a place in Grimmory's reader and closes it, long ago by now. */
    private void open(long fileId, String place) {
        planSyncs();
        readPage(userId, fileId, cfi(place), percent(place));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        savedLongAgo();
    }

    private void savedLongAgo() {
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE UserBookFileProgressEntity p SET p.lastReadTime = :at WHERE p.user.id = :id AND p.lastReadTime > :at")
                .setParameter("at", AN_HOUR_AGO).setParameter("id", userId).executeUpdate());
    }

    private String placeInMoon() {
        return placeInMoon(POSITION);
    }

    private String placeInMoon(String positionName) {
        return MoonPlace.keyOf((MoonPosition.Epub) MoonPosition.parse(new String(store.read(positionName).orElseThrow(), UTF_8)));
    }

    private MoonSyncAllRun syncAll() {
        signIn(userId, true);
        controller.syncAll();
        MoonSyncAllRun run = waitUntilDone();
        signIn(userId, false);
        return run;
    }

    private MoonSyncAllRun waitUntilDone() {
        Instant giveUp = Instant.now().plusSeconds(60);
        while (syncAll.last().running() && Instant.now().isBefore(giveUp)) {
            Thread.onSpinWait();
        }
        return syncAll.last();
    }

    private MoonSyncWarnings warnings() {
        return controller.getWarnings();
    }

    private MoonSyncFailure toldThatItFailed(String username) {
        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSendToUser(eq(username), eq(Topic.MOON_SYNC_FAILED.getPath()), message.capture());
        return (MoonSyncFailure) message.getValue();
    }
}
