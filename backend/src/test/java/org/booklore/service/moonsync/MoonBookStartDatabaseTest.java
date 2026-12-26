package org.booklore.service.moonsync;

import org.assertj.core.groups.Tuple;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** A book that is read in Grimmory first, and that Moon+ has nothing of. */
@DatabaseTest
class MoonBookStartDatabaseTest extends MoonSyncDatabaseTest {

    private static final String POSITION = "Ulysses.epub.po";

    @Autowired
    private MoonBookMatchRepository matchRepository;

    @BeforeEach
    void startBooks() {
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        planSyncs();
    }

    @Test
    void readingOnMakesItsFileAndLinksIt() {
        read(PLACE);
        read(LATER);
        stopReading();

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(store.spareFiles).isEqualTo(99);
        assertThat(entries()).containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null));
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state, MoonBookLink::moonFileName)
                .containsExactly(tuple(MoonLinkState.LINKED, "Ulysses.epub"));
    }

    @Test
    void fromThenOnItSyncsBothWays() {
        read(PLACE);
        read(LATER);
        stopReading();

        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));

        grimmoryIsAt(cfi(PLACE), percent(PLACE), LATER_ON);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(store.spareFiles).as("the file is there").isEqualTo(99);
    }

    @Test
    void onlyOpeningItDoesNothing() {
        read(PLACE);
        read(PLACE);
        stopReading();

        assertNothingDone();
    }

    /** From before this was turned on. */
    @Test
    void aBookReadEarlierIsStartedOnceItIsReadOn() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        read(PLACE);
        stopReading();
        assertNothingDone();

        read(LATER);
        stopReading();
        assertThat(placeInMoon()).isEqualTo(LATER);
    }

    @Test
    void goingBackToTheStartOfTheBookDoesNothing() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        read(START);
        stopReading();

        assertNothingDone();
    }

    @Test
    void nothingIsStartedWithTheSwitchOff() {
        settings.getProgress().setStartInMoon(false);

        assertNothingIsStarted();
    }

    @Test
    void nothingIsStartedInAFormatThatIsNotSent() {
        settings.getProgress().getExactToMoon().setEpub(false);

        assertNothingIsStarted();
    }

    @Test
    void nothingIsStartedInADryRun() {
        settings.getRunning().setDryRun(true);

        assertNothingIsStarted();
    }

    @Test
    void whatSomeoneElseReadsStartsNothing() {
        readPage(otherUserId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(otherUserId, bookFileId, cfi(LATER), percent(LATER));
        stopReading();

        assertNothingDone();
    }

    @Test
    void withoutASpareFileTheHistorySaysSoAndItIsStartedOnceThereIsOne() {
        store.spareFiles = 0;
        read(PLACE);
        read(LATER);
        stopReading();
        assertThat(entries()).containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.NO_SPARE_FILES));
        assertThat(store.list()).isEmpty();
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.MOON_FILE_MISSING);

        store.spareFiles = 1;
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.LINKED);
    }

    @Test
    void aFileThatWasDeletedIsNotMadeAgain() {
        read(PLACE);
        read(LATER);
        stopReading();
        store.remove(POSITION);
        read(EVEN_LATER);
        stopReading();

        assertThat(store.list()).isEmpty();
    }

    @Test
    void whileGoogleDriveCannotBeReachedNothingIsLinkedAndItIsStartedLater() {
        factory().failure = Problem.UNREACHABLE;
        read(PLACE);
        read(LATER);
        stopReading();
        assertThat(matchRepository.findAll()).isEmpty();

        factory().failure = null;
        read(EVEN_LATER);
        stopReading();
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
    }

    /** Books are only linked when sync is turned on, so this one could have been opened on the phone since. */
    @Test
    void aBookThatThePhoneHasByNowIsLinkedToItsFile() {
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        read(PLACE);
        read(LATER);
        stopReading();

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(store.list()).hasSize(1);
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(entries()).containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER, null),
                tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null));
    }

    @Test
    void whatWasReadOnThePhoneMeanwhileWins() {
        read(PLACE);
        read(LATER);
        moonIsAt(EVEN_LATER, 35.7, TOMORROW);
        stopReading();

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
        assertThat(store.spareFiles).isEqualTo(100);
    }

    @Test
    void aCopyWithANumberOnThePhoneIsTheBook() {
        moonIsAt("Ulysses_2.epub", EVEN_LATER, 35.7, YESTERDAY);
        read(PLACE);
        read(LATER);
        stopReading();

        assertThat(store.list()).extracting(MoonFile::name).containsExactly("Ulysses_2.epub.po");
        assertThat(new String(store.read("Ulysses_2.epub.po").orElseThrow(), UTF_8)).contains("*" + LATER + ":");
    }

    /** The phone's file of that name could be the other one's. */
    @Test
    void nothingIsStartedWhenTwoBooksHaveAFileOfThatName() {
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = em.find(LibraryEntity.class, libraryId);
            BookEntity twin = BookEntity.builder().library(library).libraryPath(library.getLibraryPaths().getFirst()).addedOn(Instant.now()).deleted(false)
                    .bookFiles(new HashSet<>()).build();
            em.persist(twin);
            em.persist(BookMetadataEntity.builder().book(twin).bookId(twin.getId()).title("Ulysses, again").build());
            em.persist(BookFileEntity.builder().book(twin).fileName(bookFileName()).fileSubPath("again").isBookFormat(true)
                    .bookType(BookFileType.EPUB).fileSizeKb(0L).initialHash("twin").currentHash("twin").addedOn(Instant.now()).build());
        });
        read(PLACE);
        read(LATER);
        stopReading();

        assertNothingDone();
    }

    @Test
    void theSettingsSayHowManySpareFilesAreLeft() {
        signIn(userId, true);
        assertThat(controller.getLinks().spareFiles()).isEqualTo(100);

        settings.getProgress().setStartInMoon(false);
        saveSettings();
        signIn(userId, true);
        assertThat(controller.getLinks().spareFiles()).as("of no interest").isNull();
    }

    // ---- Steps ----

    private void read(String place) {
        readPage(userId, bookFileId, cfi(place), percent(place));
    }

    private void stopReading() {
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    private void assertNothingIsStarted() {
        saveSettings();
        read(PLACE);
        read(LATER);
        stopReading();
        assertNothingDone();
    }

    private void assertNothingDone() {
        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(historyRepository.findAll()).isEmpty();
    }

    private String placeInMoon() {
        String position = new String(store.read(POSITION).orElseThrow(), UTF_8);
        return position.substring(position.indexOf('*') + 1, position.indexOf(':'));
    }

    private List<Tuple> entries() {
        return controller.getBookHistory(bookId, null).entries().reversed().stream()
                .map(entry -> tuple(entry.direction(), entry.result(), entry.problem())).toList();
    }
}
