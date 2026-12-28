package org.booklore.service.moonsync;

import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonStartedFileEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonNameMatch;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonDownloadRepository;
import org.booklore.repository.MoonStartedFileRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.matching.MoonMatches;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Books that are linked without <b>Sync all</b>: when they are opened, read or highlighted, and whatever Moon+ calls their file. */
@DatabaseTest
class MoonLinkIfFoundDatabaseTest extends MoonSyncDatabaseTest {

    private static final String MOON = "OPDS/Stanza iPhone/Aldiko/Moon+ Reader(Android)";
    /** Moon+'s name for a download of the book, which has no author. */
    private static final String DOWNLOADED = "Ulysses -.epub";
    /** The same after {@link #rename}. */
    private static final String RENAMED = "Odysseus -.epub";
    /** What the file is called here, and on a phone that it was copied to by hand. */
    private static final String OWN = "Ulysses.epub";

    @Autowired
    private MoonBookMatchRepository matchRepository;
    @Autowired
    private MoonDownloadRepository downloadRepository;
    @Autowired
    private MoonStartedFileRepository startedFileRepository;
    @Autowired
    private AnnotationService annotationService;

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        planSyncs();
    }

    // ---- Opening a book ----

    @ParameterizedTest
    @ValueSource(strings = {"Ulysses.epub", "Ulysses_2.epub", DOWNLOADED})
    void openingItsPageLinksAndSyncsIt(String moonFileName) {
        moonIsAt(moonFileName, PLACE, 33.8, NOW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(linkedTo()).containsExactly(moonFileName);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void openingItInTheReaderLinksItAndAsks() {
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);

        assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isTrue();
        assertThat(controller.getReaderSync(bookId, bookFileId).waitSeconds()).as("the reader doesn't wait").isZero();
        Optional<MoonReaderPlace> place = controller.openReader(bookId, bookFileId, new MoonReaderOpening(null, null, null));

        assertThat(place).hasValueSatisfying(found -> assertThat(found.cfi()).isEqualTo(cfi(PLACE)));
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(controller.getReaderSync(bookId, bookFileId).waitSeconds()).as("from now on it does").isEqualTo(3);
    }

    @Test
    void openingItCreatesNothing() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);

        assertThat(pull()).isEmpty();
        assertThat(sync()).isEmpty();
        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi(PLACE), null, percent(PLACE)))).isEmpty();
        assertThat(controller.syncHighlights(bookId, bookFileId)).isEmpty();

        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();
    }

    /** The page has asked how the book stands, which remembers what is in the folder. */
    @Test
    void whatThePhoneUploadsBetweenTwoLooksIsFound() {
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.NOT_LINKED);
        moonIsAt(PLACE, 33.8, SOON);

        pull();

        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.LINKED);
    }

    @Test
    void aDryRunLinksItAndChangesNothing() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);

        assertThat(pullOne().dryRun()).isTrue();

        assertThat(linkedTo()).containsExactly("Ulysses.epub");
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
    }

    @Test
    void whileNothingIsSyncedNothingIsLookedFor() {
        settings.getProgress().setEnabled(false);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);

        assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isFalse();
        assertThat(pull()).isEmpty();

        assertThat(matchRepository.findAll()).isEmpty();
    }

    /** Anyone's page asks, but the book of somebody else's phone is none of their business. */
    @Test
    void someoneElseOpeningItLinksNothing() {
        moonIsAt(PLACE, 33.8, NOW);
        signIn(otherUserId, false);

        assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isFalse();
        assertThat(pull()).isEmpty();
        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(null, null, null))).isEmpty();

        assertThat(matchRepository.findAll()).isEmpty();
    }

    @Test
    void whenDriveCannotBeReachedThereIsAWarningAndTheBookOpens() {
        factory().failure = Problem.UNREACHABLE;

        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(null, null, null))).isEmpty();
        assertThat(pull()).isEmpty();

        assertThat(controller.getWarnings().general()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.FOLDER_UNAVAILABLE);

        factory().failure = null;
        folderListing.forget();
        pull();
        assertThat(controller.getWarnings().general()).as("once it answers again, also without the book").isEmpty();
    }

    /** Reviewed: the files came in another order each time, which was taken for a change, and about every second time nothing was linked. */
    @RepeatedTest(12)
    void openingThePageOfABookWithSeveralFormatsLinksTheOneThatIsThere() {
        addAnotherFile(BookFileType.MOBI);
        addAnotherFile(BookFileType.PDF);
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);

        pull();

        assertThat(linkedTo()).contains(DOWNLOADED);
    }

    // ---- Highlighting, and reading ----

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void makingAHighlightLinksIt(boolean sent) {
        settings.getHighlights().setToMoon(sent);
        saveSettings();
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);

        annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(bookId).cfi(cfi(PLACE)).text("says the citizen").build());
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    @Test
    void readingOnLinksItAlsoWhenBooksAreNotStarted() {
        settings.getProgress().setStartInMoon(false);
        saveSettings();
        moonIsAt(DOWNLOADED, PLACE, 33.8, YESTERDAY);

        readOnTo(LATER);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(LATER);
    }

    // ---- What Moon+ downloads from the catalog ----

    @Test
    void whatMoonDownloadedIsStartedUnderTheNameThatItGivesIt() {
        download(MOON);

        readOnTo(LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(DOWNLOADED + ".po");
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(matchRepository.findAll().getFirst().getMatchedBy()).isEqualTo(MoonNameMatch.DOWNLOAD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"KOReader/2026.01", ""})
    void whatAnotherAppDownloadedSaysNothing(String userAgent) {
        download(userAgent.isEmpty() ? null : userAgent);
        rename();

        readOnTo(LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(RENAMED + ".po");
    }

    @Test
    void whatSomeoneElseDownloadedSaysNothing() {
        eventPublisher.publishEvent(new OpdsDownloadEvent(otherUserId, bookFileId, MOON));
        rename();

        readOnTo(LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(RENAMED + ".po");
    }

    /** The phone has the name of the title at that time. */
    @Test
    void theNameOfADownloadIsRememberedWhenTheTitleIsChanged() {
        download(MOON);
        rename();

        readOnTo(LATER);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    @Test
    void aDownloadIsRecognizedAlsoWhenTheTitleWasChangedBeforeItWasOpened() {
        download(MOON);
        rename();
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);

        pull();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    @Test
    void theLastDownloadCounts() {
        download(MOON);
        rename();
        download(MOON);

        readOnTo(LATER);

        assertThat(downloadRepository.findByUserId(userId)).hasSize(1);
        assertThat(linkedTo()).containsExactly(RENAMED);
    }

    /** Moon+ has added a random number to it. */
    @Test
    void aDownloadWithALongNameIsNotStartedButLinkedOnceItIsThere() {
        setTitle("x".repeat(150));
        download(MOON);
        readOnTo(LATER);
        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();

        moonIsAt("x".repeat(100) + "42.epub", PLACE, 33.8, YESTERDAY);
        pull();

        assertThat(linkedTo()).containsExactly("x".repeat(100) + "42.epub");
    }

    /** Read here first, and fetched to the phone afterwards. */
    @Test
    void downloadingAStartedBookTakesNoSecondSpareFile() {
        readOnTo(LATER);

        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(store.list()).extracting(MoonFile::name).containsExactly(DOWNLOADED + ".po");
        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(LATER);
        assertThat(store.spareFiles).isEqualTo(99);
    }

    /** Then the phone has another name for it than Grimmory expected. */
    @Test
    void downloadingAStartedBookThatWasRenamedStartsItAnewUnderTheNameThatThePhoneHas() {
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);

        rename();
        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly(RENAMED);
        assertThat(placeInMoon(RENAMED)).isEqualTo(LATER);
        assertThat(store.spareFiles).as("one for each name").isEqualTo(98);
        link();
        assertThat(linkedTo()).as("it doesn't go back").containsExactly(RENAMED);
        signIn(userId, true);
        assertThat(controller.getLinks().unlinked()).containsExactly(new UnlinkedMoonBook(DOWNLOADED, MoonMatches.Reason.LEFT_OVER));
    }

    /** Moon+ was faster than Grimmory: it opened the book at its start, and uploaded that over the place on closing. */
    @ParameterizedTest
    @CsvSource({"0@0#0, 0, GRIMMORY_NEWER", "5@0#0, 6, BACKWARDS"})
    void aBookThatIsOpenedBeforeItsPlaceIsThereKeepsIt(String onPhone, double percent, MoonSyncResult result) {
        readOnTo(LATER);
        String read = progress().getPositionData();
        rename();
        download(MOON);
        runPlanned(Duration.ZERO);
        moonIsAt(RENAMED, onPhone, percent, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(result);

        assertThat(progress().getPositionData()).isEqualTo(read);
        if (result == MoonSyncResult.GRIMMORY_NEWER) {
            sync();
            assertThat(placeInMoon(RENAMED)).isEqualTo(LATER);
        }
    }

    /** With long names, the phone has both. */
    @Test
    void downloadingAnotherBookWithTheSameLongBeginningLeavesTheFirstOnesLink() {
        setTitle("x".repeat(150));
        download(MOON);
        moonIsAt("x".repeat(100) + "42.epub", PLACE, 33.8, NOW);
        pull();
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "x".repeat(150)));
        long otherFile = transactionTemplate.execute(_ -> em.createQuery("SELECT f.id FROM BookFileEntity f WHERE f.book.id = :id", Long.class)
                .setParameter("id", other).getSingleResult());

        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, otherFile, MOON));
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly("x".repeat(100) + "42.epub");
        assertThat(downloadRepository.findByUserId(userId)).hasSize(2);
    }

    /** Reviewed: it already had the right name, so nothing was done, and Moon+ opened it at its start. */
    @Test
    void aBookThatCouldNotBeStartedIsStartedWhenItIsDownloaded() {
        store.spareFiles = 0;
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        store.spareFiles = 1;

        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** Then Moon+ makes the file, and knew nothing of the place here. */
    @ParameterizedTest
    @CsvSource({DOWNLOADED + ", 0@0#0, 0, GRIMMORY_NEWER", DOWNLOADED + ", 5@0#0, 6, BACKWARDS", OWN + ", 5@0#0, 6, BACKWARDS"})
    void aBookThatCouldNotBeStartedKeepsItsPlaceWhenThePhoneOpensIt(String name, String place, double percent, MoonSyncResult result) {
        store.spareFiles = 0;
        readOnTo(EVEN_LATER);
        String read = progress().getPositionData();
        moonIsAt(name, place, percent, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(result);

        assertThat(linkedTo()).containsExactly(name);
        assertThat(progress().getPositionData()).isEqualTo(read);
    }

    /** Of the same title as another, or with a long one, its place can't wait on the phone. It isn't lost for that. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBookWhoseNameCouldNotBeKnownKeepsItsPlaceWhenThePhoneOpensIt(boolean longTitle) {
        String title = longTitle ? "x".repeat(150) : "Ulysses";
        String onPhone = longTitle ? "x".repeat(100) + "42.epub" : DOWNLOADED;
        setTitle(title);
        if (!longTitle) {
            transactionTemplate.executeWithoutResult(_ -> persistTwin("Other.epub", title));
        }
        readOnTo(EVEN_LATER);
        String read = progress().getPositionData();
        assertThat(store.list()).isEmpty();
        download(MOON);
        runPlanned(Duration.ZERO);
        moonIsAt(onPhone, FAR_BACK, 6, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        assertThat(linkedTo()).containsExactly(onPhone);
        assertThat(progress().getPositionData()).isEqualTo(read);
    }

    /** Nothing was made under the first one, and nothing has to be. */
    @Test
    void aBookThatCouldNotBeStartedAndIsRenamedIsStartedUnderItsNewName() {
        store.spareFiles = 0;
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        rename();
        store.spareFiles = 1;

        readOnTo(EVEN_LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(RENAMED + ".po");
        assertThat(linkedTo()).containsExactly(RENAMED);
    }

    /** Then the place goes to the right name with the next reading, without a file under the other. */
    @Test
    void aBookThatCouldNotBeStartedAndIsDownloadedThenIsStartedUnderThatName() {
        store.spareFiles = 0;
        readOnTo(LATER);
        rename();
        download(MOON);
        store.spareFiles = 1;

        readOnTo(EVEN_LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(RENAMED + ".po");
        assertThat(placeInMoon(RENAMED)).isEqualTo(EVEN_LATER);
    }

    /** As when Drive couldn't be reached right after the download. */
    @Test
    void aBookThatCouldNotBeStartedAnewIsThatAlsoWhenItIsOnlyOpened() {
        readOnTo(LATER);
        rename();
        download(MOON);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);

        readPage(userId, bookFileId, cfi(LATER), percent(LATER));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        assertThat(linkedTo()).containsExactly(RENAMED);
        assertThat(placeInMoon(RENAMED)).isEqualTo(LATER);
    }

    /** Moved while Grimmory wasn't watching, a book comes back as another one. */
    @Test
    void aFileMadeForABookThatIsGoneIsForTheOneThatHasItsNameNow() {
        readOnTo(LATER);
        long again = transactionTemplate.execute(_ -> {
            BookEntity book = em.find(BookEntity.class, bookId);
            book.setDeleted(true);
            em.persist(book);
            return persistTwin("Ulysses.epub", "Ulysses");
        });

        link();

        assertThat(controller.getBookLinks(again)).extracting(MoonBookLink::moonFileName).containsExactly(DOWNLOADED);
    }

    @Test
    void downloadingABookThatThePhoneHasReadLeavesItsLink() {
        readOnTo(LATER);
        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, SOON);
        pullOne();

        rename();
        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(store.list()).hasSize(1);
    }

    /** Grimmory can't tell whether it was read or only opened. */
    @Test
    void downloadingABookThatWasNotStartedMakesNothing() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);

        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();
    }

    @Test
    void downloadingInADryRunMakesNothing() {
        readOnTo(LATER);
        settings.getRunning().setDryRun(true);
        saveSettings();

        rename();
        download(MOON);
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(store.list()).hasSize(1);
    }

    // ---- Started under a name that the phone doesn't have ----

    /** It opens at the start there, as Moon+ finds nothing under its name. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStartedBookGoesToMoonsOwnFileAndItsPlaceIsNotLost(boolean copiedByHand) {
        String onPhone = copiedByHand ? OWN : RENAMED;
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        if (!copiedByHand) {
            // Without Grimmory having been told of the download.
            rename();
        }
        String read = progress().getPositionData();
        moonIsAt(onPhone, START, 0, TOMORROW);

        assertThat(pull()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER));
        assertThat(linkedTo()).containsExactly(onPhone);
        assertThat(progress().getPositionData()).isEqualTo(read);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(placeInMoon(onPhone)).isEqualTo(LATER);
        link();
        assertThat(linkedTo()).as("it doesn't go back").containsExactly(onPhone);
        signIn(userId, true);
        assertThat(controller.getLinks().unlinked()).containsExactly(new UnlinkedMoonBook(DOWNLOADED, MoonMatches.Reason.LEFT_OVER));
    }

    @Test
    void whatWasReadOnThePhoneUnderTheOtherNameSinceWins() {
        readOnTo(LATER);
        moonIsAt(OWN, EVEN_LATER, 35.7, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(placeInMoon(OWN)).isEqualTo(EVEN_LATER);
    }

    /** Someone leafed on a bit there, without having been asked about their place. */
    @ParameterizedTest
    @CsvSource({"5@0#0, 6", "15@0#0, 31"})
    void aPlaceBehindOnThePhoneIsAskedAboutWhenItCouldNotKnowTheOther(String behind, double percent) {
        readOnTo(EVEN_LATER);
        String read = progress().getPositionData();
        moonIsAt(OWN, behind, percent, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        assertThat(progress().getPositionData()).isEqualTo(read);
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
    }

    /** Its link is there then, but no file of its name. Opening the book on the phone is what the message says to do. */
    @Test
    void aBookThatCouldNotBeStartedGoesToMoonsOwnFileAndNothingIsMade() {
        store.spareFiles = 0;
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(store.list()).isEmpty();
        store.spareFiles = 1;
        moonIsAt(OWN, START, 0, YESTERDAY);

        readOnTo(EVEN_LATER);

        assertThat(linkedTo()).containsExactly(OWN);
        assertThat(store.list()).extracting(MoonFile::name).containsExactly(OWN + ".po");
        assertThat(store.spareFiles).isEqualTo(1);
        assertThat(placeInMoon(OWN)).isEqualTo(EVEN_LATER);
    }

    /** Its page only looked, so the phone still doesn't know, and someone read a bit there from the start. */
    @Test
    void thePlaceIsKeptUntilThePhoneKnowsItAlsoWhenTheOtherWasLookedAtBefore() {
        readOnTo(EVEN_LATER);
        String read = progress().getPositionData();
        moonIsAt(OWN, START, 0, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        moonIsAt(OWN, FAR_BACK, 6, LATER_ON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        moonIsAt(OWN, "6@0#0", 8, TOMORROW);
        assertThat(pullOne().result()).as("and nobody has answered").isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo(read);

        controller.keepGrimmory(bookId, controller.getBookChoices(bookId).skipped().getFirst().id());
        assertThat(placeInMoon(OWN)).isEqualTo(EVEN_LATER);
        moonIsAt(OWN, LATER, 34.3, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).as("once it knows, going back there counts").isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Moon+ does that by itself when it is opened again after 5 minutes. It knows no more than before then. */
    @ParameterizedTest
    @CsvSource({START + ", 0, GRIMMORY_NEWER", "5@0#0, 6, BACKWARDS"})
    void thePlaceIsKeptAlsoWhenThePhoneUploadsItsOwnAgain(String place, double percent, MoonSyncResult result) {
        readOnTo(EVEN_LATER);
        String read = progress().getPositionData();
        moonIsAt(OWN, place, percent, LATER_ON);
        assertThat(pullOne().result()).isEqualTo(result);
        moonIsAt(OWN, place, percent, TOMORROW);
        assertThat(pull()).isEmpty();

        moonIsAt(OWN, "6@0#0", 8, TOMORROW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo(read);
    }

    /** Long after that, the left-over file says nothing about what the phone knows. */
    @Test
    void onceThePhoneKnowsThePlaceTheUsualRulesHoldAgain() {
        readOnTo(EVEN_LATER);
        moonIsAt(OWN, START, 0, SOON);
        pullOne();
        sync();
        assertThat(placeInMoon(OWN)).isEqualTo(EVEN_LATER);

        moonIsAt(OWN, START, 0.5, LATER_ON);
        assertThat(pullOne().result()).as("it may have been reset").isEqualTo(MoonSyncResult.BACKWARDS);
        moonIsAt(OWN, FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).as("someone reads it again").isEqualTo(MoonSyncResult.APPLIED);
    }

    /** They have the same title, and so the same name on the phone. */
    @Test
    void downloadingAnotherEditionMovesTheLinkToIt() {
        download(MOON);
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);
        pull();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        long otherFile = transactionTemplate.execute(_ -> em.createQuery("SELECT f.id FROM BookFileEntity f WHERE f.book.id = :id", Long.class)
                .setParameter("id", other).getSingleResult());

        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, otherFile, MOON));
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly((String) null);
        assertThat(controller.getBookLinks(other)).extracting(MoonBookLink::moonFileName).containsExactly(DOWNLOADED);
        assertThat(downloadRepository.findByUserId(userId)).hasSize(1);
    }

    /** Then the name was right, and the other file is a second one. */
    @Test
    void onceThePhoneHasReadTheStartedFileItStaysLinked() {
        startUnderItsOwnName();
        // Whatever the clocks say: nobody read on here since.
        moonIsAt(EVEN_LATER, 35.7, YESTERDAY);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(startedFileRepository.findOfBooksThatAreThere(userId)).isEmpty();

        moonIsAt(DOWNLOADED, START, 0, TOMORROW);
        link();

        assertThat(linkedTo()).containsExactly(OWN);
    }

    @Test
    void aStartedFileIsStillNotMoonsAfterGrimmoryWroteToItAgain() {
        readOnTo(LATER);
        readOnTo(EVEN_LATER);
        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(EVEN_LATER);
        moonIsAt(OWN, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(OWN);
    }

    /** V159 finds out about files made before it, and keeps how links were made. */
    @Test
    void theUpgradeKnowsWhichFilesWereMadeHere() throws IOException {
        startUnderItsOwnName();
        factory().failure = Problem.UNREACHABLE;
        assertThat(pullOne().result()).as("says nothing about Moon+'s file").isEqualTo(MoonSyncResult.FAILED);
        factory().failure = null;
        folderListing.forget();
        startedFileRepository.deleteAll();
        String migration;
        try (InputStream file = getClass().getResourceAsStream("/db/migration/V159__Know_moon_downloads_and_started_files.sql")) {
            migration = new String(file.readAllBytes(), UTF_8).replaceAll("(?m)^--.*$", "");
        }
        transactionTemplate.executeWithoutResult(_ -> em.createNativeQuery("ALTER TABLE moon_book_match ADD COLUMN number_ignored BOOLEAN NOT NULL DEFAULT TRUE").executeUpdate());

        for (String statement : migration.split(";")) {
            if (!statement.isBlank()) {
                transactionTemplate.executeWithoutResult(_ -> em.createNativeQuery(statement).executeUpdate());
            }
        }

        assertThat(startedFileRepository.findOfBooksThatAreThere(userId)).extracting(MoonStartedFileEntity::getMoonFileName).containsExactly(OWN);
        assertThat(matchRepository.findAll()).extracting(MoonBookMatchEntity::getMatchedBy).containsExactly(MoonNameMatch.NUMBER_IGNORED);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);
        pull();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** Two books have the name, so the whole library needn't be gone through each time. */
    @Test
    void whatWasLookedForInVainIsNotLookedForAgainUntilSomethingChanges() {
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);
        pull();
        folderListing.forget();
        int opened = factory().opened;
        pull();
        assertThat(factory().opened - opened).as("only the look itself").isEqualTo(1);
        assertThat(matchRepository.findAll()).isEmpty();

        transactionTemplate.executeWithoutResult(_ -> em.find(BookMetadataEntity.class, other).setTitle("Another"));
        download(MOON);
        pull();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    // ---- Steps ----

    private void download(String userAgent) {
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, bookFileId, userAgent));
    }

    /** Another book in the same library. Within a transaction. */
    private long persistTwin(String fileName, String title) {
        BookEntity book = em.find(BookEntity.class, bookId);
        BookEntity twin = BookEntity.builder().library(book.getLibrary()).libraryPath(book.getLibraryPath()).addedOn(Instant.now()).deleted(false)
                .bookFiles(new HashSet<>()).build();
        em.persist(twin);
        em.persist(BookMetadataEntity.builder().book(twin).bookId(twin.getId()).title(title).build());
        em.persist(BookFileEntity.builder().book(twin).fileName(fileName).fileSubPath("twin").isBookFormat(true).bookType(BookFileType.EPUB)
                .fileSizeKb(0L).initialHash("twin").currentHash("twin").addedOn(Instant.now()).build());
        return twin.getId();
    }

    private void rename() {
        setTitle("Odysseus");
    }

    /** As any book was before Grimmory went by the catalog, and one without a title still is. */
    private void startUnderItsOwnName() {
        setTitle(null);
        readOnTo(LATER);
        setTitle("Ulysses");
        assertThat(linkedTo()).containsExactly(OWN);
    }

    private void setTitle(String title) {
        transactionTemplate.executeWithoutResult(_ -> em.find(BookMetadataEntity.class, bookId).setTitle(title));
    }

    private void readOnTo(String place) {
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(userId, bookFileId, cfi(place), percent(place));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    private Iterable<String> linkedTo() {
        return controller.getBookLinks(bookId).stream().map(MoonBookLink::moonFileName).toList();
    }

    private String placeInMoon(String moonFileName) {
        String position = new String(store.read(moonFileName + ".po").orElseThrow(), UTF_8);
        return position.substring(position.indexOf('*') + 1, position.indexOf(':'));
    }
}
