package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.dto.moonsync.MoonSyncWarnings;
import org.booklore.model.dto.settings.MoonSyncSettings.DeviceId;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.MoonSyncWarningEntity;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonSyncWarningRepository;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** What is wrong with sync right now: raised by the sync that finds it, and gone with the next one that doesn't. */
@DatabaseTest
class MoonWarningDatabaseTest extends MoonSyncDatabaseTest {

    private static final String POSITION = "Ulysses.epub.po";

    @Autowired
    private MoonWarningService warningService;
    @Autowired
    private MoonSyncWarningRepository warningRepository;
    @Autowired
    private MoonBookMatchRepository matchRepository;

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
    }

    // ---- One book ----

    @Test
    void aBookWhoseSyncFailsSaysSoUntilOneWorks() {
        synced(PLACE);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
        drive.advance(Duration.ofMinutes(1));
        store.write(POSITION, "half a pos".getBytes(UTF_8));

        pull();
        pull();

        assertThat(warnings().general()).isEmpty();
        assertThat(warnings().books()).singleElement().satisfies(warning -> {
            assertThat(warning.kind()).isEqualTo(MoonWarningKind.PULL_FAILED);
            assertThat(warning.result()).isEqualTo(MoonSyncResult.UNREADABLE);
            assertThat(warning.bookId()).isEqualTo(bookId);
            assertThat(warning.bookTitle()).isEqualTo("Ulysses");
            assertThat(warning.bookFileId()).isEqualTo(bookFileId);
            assertThat(warning.fileName()).isEqualTo("Ulysses.epub");
            assertThat(warning.moonFileName()).isEqualTo("Ulysses.epub");
            assertThat(warning.createdAt()).isCloseTo(Instant.now(), within(Duration.ofMinutes(1)));
        });

        moonIsAt(LATER, 34.3, TOMORROW);
        pull();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void aPositionThatWasLeftAloneIsAWarningUntilSomeoneChooses() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result)
                .containsExactly(tuple(MoonWarningKind.POSITION_SKIPPED, MoonSyncResult.BACKWARDS));
        pull();
        assertThat(warnings().books()).hasSize(1);

        controller.useMoon(bookId, skipped);

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void readingOnSettlesAPositionThatWasLeftAloneToo() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        pullOne();
        assertThat(warnings().books()).extracting(MoonSyncWarning::result).containsExactly(MoonSyncResult.STALE);

        moonIsAt(EVEN_LATER, 35.7, TOMORROW);
        pullOne();

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void aPositionThatCannotBeSentIsAWarningUntilOneIs() {
        synced(PLACE);
        grimmoryIsAt("epubcfi(/6/998!/4/2/1:0)", 61, SOON);
        sync();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result)
                .containsExactly(tuple(MoonWarningKind.PUSH_SKIPPED, MoonSyncResult.UNRESOLVABLE));

        pull();
        assertThat(warnings().books()).as("opening the page sends nothing").hasSize(1);

        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        sync();
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: every book that was read on a Kobo or in KOReader would have had one. */
    @Test
    void thatOnlyAPercentageIsKnownIsNoWarning() {
        synced(PLACE);
        grimmoryIsAt(null, 60, SOON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNRESOLVABLE);

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void withoutADeviceIdToBorrowItIsAWarningToo() {
        settings.getProgress().setDeviceId(DeviceId.BORROWED);
        saveSettings();
        store.write("Ulysses.epub.an", "not a notes file".getBytes(UTF_8));
        link();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);

        sync();

        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result)
                .containsExactly(tuple(MoonWarningKind.PUSH_SKIPPED, MoonSyncResult.NO_DEVICE_ID));
    }

    /** Opening the book's page only looks at Moon+'s position, and that works. */
    @Test
    void aPositionThatCouldNotBeSentStaysAWarningWhenThePageIsOpened() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        store.readOnly = true;
        sync();
        assertThat(warnings().general()).as("every book can still be read").isEmpty();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.PUSH_FAILED, MoonSyncResult.FAILED, Problem.READ_ONLY));

        pull();
        assertThat(warnings().books()).hasSize(1);

        store.readOnly = false;
        sync();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: looking at Moon+'s position fails first then, and once that worked again nothing said that Grimmory's wasn't sent. */
    @Test
    void aPositionThatCouldNotBeSentInAnOutageStaysAWarningAfterIt() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        factory().failure = Problem.UNREACHABLE;
        sync();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem).containsExactlyInAnyOrder(
                tuple(MoonWarningKind.PULL_FAILED, Problem.UNREACHABLE), tuple(MoonWarningKind.PUSH_FAILED, Problem.UNREACHABLE));

        factory().failure = null;
        pull();
        assertThat(warnings().general()).isEmpty();
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.PUSH_FAILED);

        sync();
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void whatWasReadInAnOutageIsStillToBeSentAfterIt() {
        synced(PLACE);
        planSyncs();
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        factory().failure = Problem.UNREACHABLE;
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(warnings().books()).as("only opened").extracting(MoonSyncWarning::kind).doesNotContain(MoonWarningKind.PUSH_FAILED);

        readPage(userId, bookFileId, cfi(LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).contains(MoonWarningKind.PUSH_FAILED);
    }

    @Test
    void anOutageWithNothingToSendOnlyKeepsMoonsPositionFromBeingRead() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;

        sync();

        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.PULL_FAILED);
    }

    @Test
    void takingOverMoonsPositionLeavesNothingToSend() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        store.readOnly = true;
        sync();

        moonIsAt(EVEN_LATER, 35.7, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** Reviewed: the warning stayed, although both sides were at one place by then. */
    @Test
    void goingToThatPlaceOnThePhoneLeavesNothingToSendEither() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        store.readOnly = true;
        sync();

        moonIsAt(LATER, 34.3, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.ALREADY_THERE);

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void theLinkTakesItsWarningsWithIt() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();

        matchRepository.deleteAll();

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
        assertThat(warningRepository.findAll()).isEmpty();
    }

    /** The match is the same row then. */
    @Test
    void anotherCopyInMoonStartsWithoutWarnings() {
        moonIsAt("Ulysses_1.epub", PLACE, 33.8, NOW);
        link();
        pullOne();
        moonIsAt("Ulysses_1.epub", START, 0, SOON);
        pullOne();
        assertThat(warnings().books()).hasSize(1);

        moonIsAt("Ulysses_2.epub", LATER, 34.3, LATER_ON);
        clearInvocations(messaging);
        link();
        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_WARNINGS.getPath()), any(Object.class));

        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    // ---- Every book ----

    @ParameterizedTest
    @EnumSource(value = Problem.class, names = {"CREDENTIALS_NOT_SET", "CREDENTIALS_REJECTED", "FOLDER_NOT_SHARED", "UNREACHABLE", "RATE_LIMITED"})
    void whatKeepsEveryBookFromSyncingIsSaidOnceUntilASyncWorks(Problem problem) {
        synced(PLACE);
        factory().failure = problem;

        pull();
        pull();

        assertThat(warnings().general()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem, MoonSyncWarning::bookId)
                .containsExactly(tuple(MoonWarningKind.FOLDER_UNAVAILABLE, problem, null));
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.PULL_FAILED, problem));

        factory().failure = null;
        assertThat(pull()).as("nothing new").isEmpty();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void saysWhatIsWrongByNow() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;
        pull();
        factory().failure = Problem.CREDENTIALS_REJECTED;
        pull();

        assertThat(warnings().general()).extracting(MoonSyncWarning::problem).containsExactly(Problem.CREDENTIALS_REJECTED);
    }

    @Test
    void linkingBooksFindsOutAboutTheFolderToo() {
        factory().failure = Problem.FOLDER_NOT_SHARED;
        assertThatThrownBy(this::link).isInstanceOf(MoonStoreException.class);
        assertThat(warnings().general()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.FOLDER_UNAVAILABLE, Problem.FOLDER_NOT_SHARED));

        factory().failure = null;
        link();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    /** It works without Moon+'s folder, so it says nothing about that. */
    @Test
    void undoingASyncDoesNotMakeTheFolderWork() {
        synced(PLACE);
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        factory().failure = Problem.UNREACHABLE;
        pull();

        assertThat(controller.undo(bookId, controller.getBookChoices(bookId).undoable().getFirst().id()))
                .extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE);

        assertThat(warnings().general()).hasSize(1);
        assertThat(warnings().books()).hasSize(1);
    }

    // ---- Dry run ----

    @Test
    void whatADryRunWouldDoIsNoWarningButThatItFailsIs() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();
        grimmoryIsAt("epubcfi(/6/998!/4/2/1:0)", 61, SOON);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNRESOLVABLE);
        moonIsAt(START, 0, LATER_ON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);

        factory().failure = Problem.UNREACHABLE;
        pull();
        assertThat(warnings().general()).hasSize(1);
        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.PULL_FAILED);
    }

    @Test
    void aDryRunDoesNotSettleWhatIsOpen() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        settings.getRunning().setDryRun(true);
        saveSettings();

        controller.useMoon(bookId, skipped);

        assertThat(warnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.POSITION_SKIPPED);
    }

    // ---- Who is told ----

    @Test
    void onlyTheLinkedUserAndAdminsSeeWarnings() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;
        pull();

        signIn(otherUserId, false);
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
        signIn(otherUserId, true);
        assertThat(warnings().general()).hasSize(1);
        assertThat(warnings().books()).hasSize(1);
    }

    @Test
    void whatIsNotSyncedHasNoWarnings() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);
        store.readOnly = true;
        sync();
        assertThat(warnings().books()).hasSize(1);

        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        assertThat(warnings().books()).as("nothing is sent any more").isEmpty();

        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        transactionTemplate.executeWithoutResult(_ -> em.find(BookLoreUserEntity.class, userId).getLibraries().clear());
        assertThat(warnings().books()).as("the linked user can't open the book").isEmpty();
        signIn(otherUserId, true);
        assertThat(warnings().books()).isEmpty();
        signIn(userId, false);

        settings.getConnection().setEnabled(false);
        saveSettings();
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    @Test
    void theLinkedUserIsToldWhenSomethingChangesAndOnlyThen() {
        synced(PLACE);
        clearInvocations(messaging);
        factory().failure = Problem.UNREACHABLE;
        pull();
        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_WARNINGS.getPath()), any(Object.class));

        clearInvocations(messaging);
        pull();
        verify(messaging, never()).convertAndSendToUser(any(), eq(Topic.MOON_SYNC_WARNINGS.getPath()), any(Object.class));

        factory().failure = null;
        pull();
        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_WARNINGS.getPath()), any(Object.class));
    }

    // ---- Kept ----

    @Test
    void whatWasSettledIsKeptForAWhile() {
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;
        pull();
        factory().failure = null;
        pull();
        assertThat(warningRepository.findAll()).hasSize(2).allSatisfy(warning -> assertThat(warning.getClearedAt()).isNotNull());

        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonSyncWarningEntity w SET w.clearedAt = :at WHERE w.match IS NULL")
                .setParameter("at", Instant.now().minus(MoonSyncHistory.KEEP).minusSeconds(60)).executeUpdate());
        warningService.prune();

        assertThat(warningRepository.findAll()).extracting(MoonSyncWarningEntity::getKind).containsExactly(MoonWarningKind.PULL_FAILED);
    }

    /** V155 warns about what was left alone before it. */
    @Test
    void whatWasLeftAloneBeforeTheUpgradeIsAWarning() throws IOException {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();
        MoonSyncHistoryEntry skipped = controller.getBookChoices(bookId).skipped().getFirst();
        warningRepository.deleteAll();
        String insert;
        try (InputStream migration = getClass().getResourceAsStream("/db/migration/V155__Create_moon_sync_warning.sql")) {
            String text = new String(migration.readAllBytes(), UTF_8);
            insert = text.substring(text.indexOf("INSERT"), text.lastIndexOf(';'));
        }

        for (int i = 0; i < 2; i++) {
            transactionTemplate.executeWithoutResult(_ -> em.createNativeQuery(insert).executeUpdate());
        }

        assertThat(warnings().books()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result, MoonSyncWarning::createdAt)
                .containsExactly(tuple(MoonWarningKind.POSITION_SKIPPED, MoonSyncResult.BACKWARDS, skipped.createdAt()));
        controller.useMoon(bookId, skipped.id());
        assertThat(warnings()).isEqualTo(MoonSyncWarnings.NONE);
    }

    private MoonSyncWarnings warnings() {
        return controller.getWarnings();
    }

    private String placeInMoon() {
        String position = new String(store.read(POSITION).orElseThrow(), UTF_8);
        return position.substring(position.indexOf('*') + 1, position.indexOf(':'));
    }
}
