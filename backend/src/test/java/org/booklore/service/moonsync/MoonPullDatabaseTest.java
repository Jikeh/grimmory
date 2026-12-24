package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.controller.MoonSyncController;
import org.booklore.exception.APIException;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.KoreaderUserEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonSyncStateEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.repository.MoonSyncHistoryRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserBookFileProgressRepository;
import org.booklore.repository.UserBookProgressRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.BookService;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.hardcover.HardcoverSyncService;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.booklore.service.progress.ReadingProgressService;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Pulling Moon+'s position through the facade, with Grimmory's own progress services on the real schema and Moon+'s
 * folder in memory. The positions are a phone's ({@code samples/device/ulysses.json}). Each step runs in its own
 * transaction, as in Grimmory, so nothing is rolled back at the end.
 */
@DatabaseTest
@SpringBootTest(classes = BookloreApplication.class)
@TestPropertySource(properties = {
        "app.path-config=build/tmp/test-config",
        "app.bookdrop-folder=build/tmp/test-bookdrop",
        "spring.main.allow-bean-definition-overriding=true",
        "spring.task.scheduling.enabled=false",
        "app.task.scan-library-cron=*/1 * * * * *",
        "app.task.process-bookdrop-cron=*/1 * * * * *",
        "app.features.oidc-enabled=false",
        "spring.jpa.properties.hibernate.connection.provider_disables_autocommit=false"
})
@Import(MoonBookLinkDatabaseTest.TestConfig.class)
class MoonPullDatabaseTest {

    private static final String CHAPTER_START = "15@0#0";
    private static final String PLACE = "15@0#24956";
    private static final String LATER = "15@0#35533";
    private static final String EVEN_LATER = "15@0#68204";
    private static final String FAR_BACK = "5@0#0";
    /** Chapter 99 doesn't exist. */
    private static final String NOWHERE = "99@0#0";
    private static final Instant NOW = Instant.now();
    private static final Instant YESTERDAY = NOW.minus(Duration.ofDays(1));
    private static final Instant TOMORROW = NOW.plus(Duration.ofDays(1));

    @TempDir
    private Path directory;

    @Autowired
    private MoonSyncService moonSync;
    @Autowired
    private MoonBookLinkService linkService;
    @Autowired
    private MoonSyncHistory history;
    @Autowired
    private MoonSyncController controller;
    @Autowired
    private MoonStoreFactory storeFactory;
    @Autowired
    private AppSettingService appSettingService;
    @Autowired
    private ReadingProgressService readingProgressService;
    @Autowired
    private BookService bookService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private BookLoreUserTransformer userTransformer;
    @Autowired
    private UserBookFileProgressRepository progressRepository;
    @Autowired
    private UserBookProgressRepository bookProgressRepository;
    @Autowired
    private MoonSyncStateRepository stateRepository;
    @Autowired
    private MoonSyncHistoryRepository historyRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @MockitoBean
    private HardcoverSyncService hardcover;
    @PersistenceContext
    private EntityManager em;

    private final MutableClock drive = new MutableClock(NOW);
    private final InMemoryMoonStore store = new InMemoryMoonStore(drive);
    private final MoonSyncSettings settings = new MoonSyncSettings();
    private Path file;
    private MoonCfiConverter converter;
    private long libraryId;
    private long userId;
    private long otherUserId;
    private long bookId;
    private long bookFileId;

    @BeforeEach
    void setUp() throws IOException {
        file = directory.resolve("Ulysses.epub");
        restoreBook();
        converter = new MoonCfiConverter(EpubPackage.read(file), MoonRenderMode.DEFAULT);
        factory().store = store;
        factory().failure = null;
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = LibraryEntity.builder().name("Pulled").icon("book").watch(false).build();
            em.persist(library);
            LibraryPathEntity path = LibraryPathEntity.builder().library(library).path(directory.toString()).build();
            em.persist(path);
            BookLoreUserEntity user = persistUser("pulling", library);
            otherUserId = persistUser("not pulling", library).getId();
            em.persist(KoreaderUserEntity.builder().username("pulling").password("-").passwordMD5("-").syncEnabled(true).bookLoreUser(user).build());
            BookEntity book = BookEntity.builder().library(library).libraryPath(path).addedOn(Instant.now()).deleted(false)
                    .bookFiles(new HashSet<>()).build();
            em.persist(book);
            em.persist(BookMetadataEntity.builder().book(book).bookId(book.getId()).title("Ulysses").build());
            BookFileEntity bookFile = BookFileEntity.builder().book(book).fileName("Ulysses.epub").fileSubPath("").isBookFormat(true)
                    .bookType(BookFileType.EPUB).fileSizeKb(0L).initialHash("hash").currentHash("hash").addedOn(Instant.now()).build();
            em.persist(bookFile);
            libraryId = library.getId();
            userId = user.getId();
            bookId = book.getId();
            bookFileId = bookFile.getId();
        });
        settings.getConnection().setEnabled(true);
        settings.getConnection().setLinkedUserId(userId);
        settings.getConnection().setDriveFolderId("folder-" + System.nanoTime());
        settings.getProgress().setEnabled(true);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        signIn(userId, false);
    }

    @AfterEach
    void cleanUp() {
        saveSettings(new MoonSyncSettings());
        SecurityContextHolder.clearContext();
        transactionTemplate.executeWithoutResult(_ -> {
            em.createQuery("DELETE FROM KoreaderUserEntity k WHERE k.bookLoreUser.id = :id").setParameter("id", userId).executeUpdate();
            em.remove(em.find(BookLoreUserEntity.class, userId));
            em.remove(em.find(BookLoreUserEntity.class, otherUserId));
            em.remove(em.find(LibraryEntity.class, libraryId));
        });
    }

    // ---- What changed ----

    @Test
    void takesOverMoonsPositionToTheCharacterAndTellsTheOtherReaders() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(entry).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note, MoonSyncHistoryEntry::kind,
                        MoonSyncHistoryEntry::moonPlace, MoonSyncHistoryEntry::bookTitle, MoonSyncHistoryEntry::grimmoryPercent, MoonSyncHistoryEntry::dryRun)
                .containsExactly(MoonSyncResult.APPLIED, null, MoonSyncKind.PROGRESS, PLACE, "Ulysses", null, false);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progress().getPositionHref()).isEqualTo(converter.toCfi(15, 0, 24956).orElseThrow().href());
        assertThat(progress().getProgressPercent()).isCloseTo(percent(PLACE), within(0.06f)).isEqualTo(entry.incomingPercent());
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        assertThat(bookProgress().getEpubProgress()).isEqualTo(cfi(PLACE));
        assertThat(bookProgress().getKoreaderProgressPercent()).isCloseTo(percent(PLACE) / 100, within(0.001f));
        verify(hardcover).syncProgressToHardcover(eq(bookId), eq(entry.incomingPercent()), eq(userId));
    }

    @Test
    void doesNothingWhenNeitherSideChanged() {
        synced(PLACE);
        UserBookFileProgressEntity before = progress();

        assertThat(pull()).isEmpty();
        // Moon+ writes the file again without anyone having read, and its percentage can differ for one place.
        moonIsAt(PLACE, 34.1, TOMORROW);
        assertThat(pull()).isEmpty();

        assertThat(progress().getLastReadTime()).isEqualTo(before.getLastReadTime());
        assertThat(state().getMoonModifiedAt()).isEqualTo(TOMORROW.truncatedTo(ChronoUnit.MILLIS));
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);
    }

    @Test
    void keepsGrimmorysPositionWhenOnlyThatChanged() {
        synced(PLACE);
        grimmoryIsAt(page(LATER, EVEN_LATER), percent(EVEN_LATER), TOMORROW);

        assertThat(pull()).isEmpty();
        moonIsAt(PLACE, 33.8, TOMORROW.plusSeconds(60));
        assertThat(pull()).isEmpty();

        assertThat(progress().getPositionData()).isEqualTo(page(LATER, EVEN_LATER));
    }

    @Test
    void openingTheBookInGrimmoryIsNotReadingOn() {
        synced(PLACE);
        // The reader saves the page it shows, long after Moon+ was read.
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void openingTheBookAtAPercentageIsNotReadingOnEither() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        assertThat(progress().getPositionData()).isNull();
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void whenBothChangedTheNewerWins() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, TOMORROW.minusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(pull()).as("decided already").isEmpty();

        moonIsAt("15@1#0", 37.2, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi("15@1#0"));
    }

    @Test
    void openingTheBookAfterGrimmoryWonIsNotReadingOn() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(CHAPTER_START, 32.6, YESTERDAY);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(60));
        grimmoryIsAt(page(CHAPTER_START, LATER), percent(LATER), TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** The reader rounds to a page, so it can show the one after the percentage (foliate's {@code paginator.js}). */
    @Test
    void openingTheBookAtAPercentageCanShowTheNextPage() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        String nextPage = page("15@0#30000", LATER);
        assertThat(percent("15@0#30000")).isGreaterThan(percent(PLACE) + 0.11f);
        grimmoryIsAt(nextPage, percent(LATER), TOMORROW);
        moonIsAt("15@1#0", 37.2, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void readingOnByLessThanAPageAfterAPercentageIsNotLostToOlderReading() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        grimmoryIsAt(page("15@0#30000", LATER), percent(LATER), TOMORROW);
        moonIsAt("15@0#27000", 33.8, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
    }

    /** Moon+'s own percentage can lag behind its place. */
    @Test
    void readingOnInMoonCountsAlthoughItsPercentageStaysTheSame() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(EVEN_LATER, progress().getProgressPercent(), NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getProgressPercent()).isCloseTo(percent(EVEN_LATER), within(0.1f));
    }

    // ---- The first sync ----

    @Test
    void theFirstSyncGoesByTheTimesAlone() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        forgetState();
        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).as("without the guard against going back").isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    @Test
    void grimmoryWinsATie() {
        moonIsAt(PLACE, 33.8, NOW);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), store.find("Ulysses.epub.po").orElseThrow().modifiedAt());
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
    }

    @Test
    void theFirstSyncOfTwoSidesAtOnePlaceOnlyRemembersThem() {
        String page = page(CHAPTER_START, LATER);
        grimmoryIsAt(page, percent(LATER), YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.ALREADY_THERE);

        assertThat(progress().getPositionData()).isEqualTo(page);
        assertThat(state().getGrimmoryPosition()).isEqualTo(page);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    // ---- Going back ----

    @Test
    void neverGoesBackFarOnItsOwn() {
        synced(PLACE);
        moonIsAt(FAR_BACK, 33.7, TOMORROW);

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(entry.result()).as("by the place, not by Moon+'s percentage").isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(entry.incomingPercent()).isCloseTo(percent(FAR_BACK), within(0.06f));
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(pull()).isEmpty();

        moonIsAt(CHAPTER_START, 32.6, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).as("a little is fine").isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Reviewed: the exact place was added for the position that had just been skipped. */
    @Test
    void aSkippedStepBackIsNotTakenOverLaterToAddTheExactPlace() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();

        assertThat(pull()).isEmpty();
        assertThat(progress().getProgressPercent()).isCloseTo(percent(PLACE), within(0.06f));
    }

    @Test
    void skipsAnOldPositionThatMoonUploadedAgain() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt(PLACE, 33.8, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(pull()).isEmpty();

        moonIsAt(LATER, 34.3, TOMORROW.plusSeconds(60));
        assertThat(pull()).as("where Moon+ really is").isEmpty();
        moonIsAt(EVEN_LATER, 35.7, TOMORROW.plusSeconds(120));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- Exact or not ----

    @Test
    void fallsBackToThePercentageForAPlaceThatIsNotInTheBook() {
        synced(PLACE);
        moonIsAt(NOWHERE, 40.5, TOMORROW);

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note)
                .containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.PERCENT_ONLY);

        assertThat(progress().getPositionData()).as("the reader would open there").isNull();
        assertThat(progress().getPositionHref()).isNull();
        assertThat(progress().getProgressPercent()).isEqualTo(40.5f);
        assertThat(state().isPositionUnresolvable()).isTrue();
        assertThat(pull()).isEmpty();
    }

    @Test
    void addsTheExactPlaceOnceTheBookCanBeRead() throws IOException {
        Files.writeString(file, "not a book");
        moonIsAt(PLACE, 33.8, NOW);
        link();
        assertThat(pullOne().note()).isEqualTo(MoonSyncNote.PERCENT_ONLY);
        assertThat(pull()).isEmpty();

        restoreBook();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void withTheSwitchForExactPositionsOffOnlyThePercentageIsTakenOver() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        moonIsAt(PLACE, 40, NOW);
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, null);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).as("of the place, not Moon+'s own").isCloseTo(percent(PLACE), within(0.06f));
        assertThat(pull()).isEmpty();

        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(pull()).isEmpty();
    }

    /** readsync: {@code test_diff.py}, a missing CFI forces the update although the percentage matches. */
    @Test
    void aMissingCfiIsAddedAlthoughThePercentageIsTheSame() {
        // An early readsync stored Moon+'s position as it is.
        grimmoryIsAt("1738611943423*15@0#24956:33.8%", Math.round(percent(PLACE) * 10) / 10f, TOMORROW);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    /** What readsync wrote: Moon+'s own percentage, which differs from the place's. */
    @Test
    void aMissingCfiIsAddedToThePercentageMoonItselfGives() {
        assertThat(percent(EVEN_LATER)).isGreaterThan(35.7f + 0.2f);
        grimmoryIsAt(null, 35.7f, TOMORROW);
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void theEndOfTheBookMakesItReadAlsoWhenGrimmoryShowsThatPlace() {
        grimmoryIsAt(cfi("24@0#1914"), 97, YESTERDAY);
        moonIsAt("24@0#1914", 100, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    @Test
    void theEndOfTheBookMakesItRead() {
        moonIsAt("24@0#1914", 100, YESTERDAY);
        link();

        assertThat(pullOne().incomingPercent()).isEqualTo(100);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        assertThat(bookProgress().getDateFinished()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
    }

    /** Moon+ can give one place several percentages. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theEndOfTheBookMakesItReadAlsoWhenMoonOnlyChangesThePercentage(boolean exact) {
        settings.getProgress().getExactToGrimmory().setEpub(exact);
        saveSettings();
        synced(EVEN_LATER);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(120));
        assertThat(pull()).isEmpty();
    }

    /** Finished on the phone, where the last page isn't 100%, and marked as read here. */
    @Test
    void aStatusSetByHandAfterThatReadingStays() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        setStatus(ReadStatus.READ, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);

        moonIsAt(LATER, 34, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).as("read again").isEqualTo(ReadStatus.READING);
    }

    /** Moon+ writes its position again when a book is only opened. */
    @Test
    void addingTheExactPlaceIsNotReadingOn() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();
        pullOne();
        setStatus(ReadStatus.READ, NOW);
        moonIsAt(PLACE, 33.8, TOMORROW);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(progress().getLastReadTime()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    /** Resetting the progress leaves no status, but the time of the reset. */
    @Test
    void aResetIsNoStatusSetByHand() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        setStatus(null, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
    }

    @Test
    void theEndOfTheBookIsNotAnOldPositionWhenGrimmoryIsNearIt() {
        synced(EVEN_LATER);
        moonIsAt(LATER, 98, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(120));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
    }

    @Test
    void theEndOfTheBookIsAnOldPositionForWhoReadsItAgain() {
        moonIsAt(EVEN_LATER, 100, YESTERDAY);
        link();
        pullOne();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW);
        moonIsAt(CHAPTER_START, 6, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW.plusSeconds(120));
        moonIsAt(EVEN_LATER, 100, NOW.plusSeconds(180));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    /** Kobo sync keeps the percentage and the file in the book, but no CFI. */
    @Test
    void readingOnTheKoboIsNotAMissingExactPlace() {
        synced(PLACE);
        transactionTemplate.executeWithoutResult(_ -> {
            UserBookFileProgressEntity onKobo = progress();
            onKobo.setPositionData(null);
            onKobo.setPositionHref("OEBPS/chapter-12.xhtml");
        });

        assertThat(pull()).isEmpty();
        assertThat(progress().getPositionHref()).isEqualTo("OEBPS/chapter-12.xhtml");
    }

    // ---- Several files of a book ----

    @Test
    void theBookStaysWithTheFileThatWasReadLast() {
        long otherFileId = addAnotherFile(BookFileType.EPUB);
        grimmoryIsAt(otherFileId, null, 80, NOW);
        moonIsAt(FAR_BACK, 6, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(progress().getLastReadTime()).isCloseTo(YESTERDAY, within(1, ChronoUnit.SECONDS));
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
        assertThat(readingProgressService.fetchUserFileProgress(userId, Set.of(bookId)).get(bookId).getBookFile().getId()).isEqualTo(otherFileId);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    /** The reader opens an EPUB where the book says, also when the book was heard last. */
    @Test
    void theReaderOpensMoonsPositionAlsoWhenAnotherFormatWasReadLast() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), NOW.minus(Duration.ofDays(2)));
        grimmoryIsAt(addAnotherFile(BookFileType.AUDIOBOOK), "1000", 80, NOW);
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        Book book = bookService.getBook(bookId, false);
        assertThat(book.getEpubProgress().getCfi()).isEqualTo(cfi(PLACE));
        assertThat(book.getEpubProgress().getPercentage()).isCloseTo(percent(PLACE), within(0.1f));
        assertThat(book.getAudiobookProgress().getPercentage()).isEqualTo(80);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    @Test
    void theBookFollowsMoonWhenItsFileWasReadLast() {
        grimmoryIsAt(addAnotherFile(BookFileType.EPUB), null, 80, YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(bookProgress().getEpubProgress()).isEqualTo(cfi(PLACE));
        assertThat(readingProgressService.fetchUserFileProgress(userId, Set.of(bookId)).get(bookId).getBookFile().getId()).isEqualTo(bookFileId);
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldDoAndTheRealRunDoesIt() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        link();

        for (int i = 0; i < 2; i++) {
            assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncResult.APPLIED, true);
        }
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
        assertThat(bookProgressRepository.findByUserIdAndBookId(userId, bookId)).as("nothing for KOReader either").isEmpty();
        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries()).as("the same result, once").hasSize(1);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncResult.APPLIED, false);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void whatADryRunSawIsNotAnOldPosition() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(LATER, 34.3, NOW.plusSeconds(60));
        pullOne();
        moonIsAt(EVEN_LATER, 35.7, NOW.plusSeconds(120));
        pullOne();
        settings.getRunning().setDryRun(false);
        saveSettings();
        moonIsAt(LATER, 34.3, NOW.plusSeconds(180));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- Who and what ----

    @Test
    void onlyTheLinkedUserAndAdminsStartASync() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        signIn(otherUserId, false);
        assertThat(pull()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries()).isEmpty();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();

        signIn(otherUserId, true);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(progress().getPositionData()).as("the linked user's").isEqualTo(cfi(PLACE));
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);
    }

    @Test
    void neverPullsABookTheLinkedUserCannotOpen() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        transactionTemplate.executeWithoutResult(_ -> em.find(BookLoreUserEntity.class, userId).getLibraries().clear());

        signIn(otherUserId, true);
        assertThat(pull()).isEmpty();
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();

        signIn(userId, false);
        assertThatThrownBy(() -> controller.pullBook(bookId)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.getBookHistory(bookId, null)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.getHistory(null)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void doesNothingWithASwitchOff() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        assertThat(moonSync.linksOf(bookId)).extracting(MoonBookLink::synced).containsExactly(true);

        settings.getProgress().setEnabled(false);
        saveSettings();
        assertThat(pull()).isEmpty();
        assertThat(moonSync.linksOf(bookId)).extracting(MoonBookLink::synced).containsExactly(false);

        settings.getProgress().setEnabled(true);
        settings.getConnection().setEnabled(false);
        saveSettings();
        int opened = factory().opened;
        assertThat(pull()).isEmpty();
        assertThat(factory().opened).isEqualTo(opened);
        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
    }

    @Test
    void twoPullsAtOnceDoItOnce() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        List<CompletableFuture<List<MoonSyncHistoryEntry>>> pulls = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
            signIn(userId, false);
            try {
                return pull();
            } finally {
                SecurityContextHolder.clearContext();
            }
        })).limit(4).toList();

        assertThat(pulls.stream().map(CompletableFuture::join).flatMap(List::stream)).extracting(MoonSyncHistoryEntry::result)
                .containsExactly(MoonSyncResult.APPLIED);
    }

    // ---- What goes wrong ----

    @Test
    void saysWhyMoonsFolderCouldNotBeReadAndTriesAgain() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        factory().failure = Problem.UNREACHABLE;

        for (int i = 0; i < 2; i++) {
            assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem)
                    .containsExactly(MoonSyncResult.FAILED, Problem.UNREACHABLE);
        }
        assertThat(moonSync.historyOf(bookId, null).entries()).hasSize(1);

        factory().failure = null;
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aFileWithoutAPositionInAnEpubChangesNothing() {
        synced(PLACE);
        for (String content : List.of("1738611943423*12:33.8%", "", "half a pos")) {
            drive.advance(Duration.ofMinutes(1));
            store.write("Ulysses.epub.po", content.getBytes(UTF_8));
            assertThat(pullOne().result()).isEqualTo(MoonSyncResult.UNREADABLE);
        }
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));

        moonIsAt(LATER, 34.3, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void aBookWithNotesButNoPositionIsLeftAlone() {
        store.write("Ulysses.epub.an", "not a notes file".getBytes(UTF_8));
        link();
        assertThat(pull()).isEmpty();

        moonIsAt(PLACE, 33.8, NOW);
        assertThat(pullOne().result()).as("notes that can't be read don't matter").isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- What was synced goes with the link ----

    @Test
    void aReplacedBookFileStartsOver() {
        synced(PLACE);

        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));

        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(pull()).as("not linked").isEmpty();

        moonIsAt(FAR_BACK, 6, TOMORROW);
        link();
        assertThat(pullOne().result()).as("a first sync again, without the guard against going back").isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void anotherCopyInMoonStartsOverAndTheOldOneIsMentionedOnce() {
        moonIsAt("Ulysses_12.epub", PLACE, 33.8, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt("Ulysses_12.epub", LATER, 34.3, NOW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        moonIsAt("Ulysses.epub", PLACE, 33.8, TOMORROW);
        link();
        link();

        assertThat(stateRepository.findAll()).isEmpty();
        assertThat(moonSync.historyOf(bookId, null).entries())
                .extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::moonFileName)
                .containsExactly(tuple(MoonSyncKind.LINK, MoonSyncResult.OTHER_COPY, "Ulysses_12.epub"),
                        tuple(MoonSyncKind.PROGRESS, MoonSyncResult.APPLIED, "Ulysses_12.epub"),
                        tuple(MoonSyncKind.PROGRESS, MoonSyncResult.APPLIED, "Ulysses_12.epub"));
        assertThat(pullOne().result()).as("seen in the other copy only").isEqualTo(MoonSyncResult.APPLIED);
    }

    // ---- History ----

    @Test
    void theHistoryComesInPagesNewestFirstAndIsKeptFor90Days() {
        synced(PLACE);
        for (int i = 1; i <= 60; i++) {
            history.addOtherCopy(userId, bookFileId, "Ulysses_" + i + ".epub");
        }

        MoonSyncHistoryPage first = moonSync.historyOf(bookId, null);
        MoonSyncHistoryPage second = moonSync.historyOf(bookId, first.next());
        assertThat(first.entries()).hasSize(50).first().extracting(MoonSyncHistoryEntry::moonFileName).isEqualTo("Ulysses_60.epub");
        assertThat(second.entries()).hasSize(11).last().extracting(MoonSyncHistoryEntry::kind).isEqualTo(MoonSyncKind.PROGRESS);
        assertThat(second.next()).isNull();
        assertThat(moonSync.history(null)).isEqualTo(first);

        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonSyncHistoryEntity h SET h.createdAt = :old WHERE h.id = :id")
                .setParameter("old", Instant.now().minus(Duration.ofDays(91))).setParameter("id", second.entries().getLast().id()).executeUpdate());
        history.prune();
        assertThat(historyRepository.count()).isEqualTo(60);
    }

    // ---- Steps ----

    private BookLoreUserEntity persistUser(String name, LibraryEntity library) {
        BookLoreUserEntity user = BookLoreUserEntity.builder().username(name).passwordHash("-").name("reader")
                .createdAt(LocalDateTime.now()).libraries(new HashSet<>(List.of(library))).build();
        user.setPermissions(UserPermissionsEntity.builder().user(user).build());
        em.persist(user);
        return user;
    }

    /** Both sides are at one place, and know it. */
    private void synced(String place) {
        moonIsAt(place, 33.8, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    private void moonIsAt(String place, double percent, Instant at) {
        moonIsAt("Ulysses.epub", place, percent, at);
    }

    private void moonIsAt(String moonFileName, String place, double percent, Instant at) {
        drive.advance(Duration.between(drive.instant(), at));
        store.write(moonFileName + ".po", ("1738611943423*" + place + ":" + percent + "%").getBytes(UTF_8));
    }

    private void grimmoryIsAt(String position, float percent, Instant at) {
        grimmoryIsAt(bookFileId, position, percent, at);
    }

    private void grimmoryIsAt(long fileId, String position, float percent, Instant at) {
        readingProgressService.updateFileProgress(userId, bookId, new BookFileProgress(fileId, position, null, percent, null, null), at);
        // Also when it goes back in time.
        transactionTemplate.executeWithoutResult(_ -> progressRepository.findByUserIdAndBookFileId(userId, fileId).orElseThrow().setLastReadTime(at));
        clearInvocations(hardcover);
    }

    private void setStatus(ReadStatus status, Instant at) {
        transactionTemplate.executeWithoutResult(_ -> {
            UserBookProgressEntity progress = bookProgressRepository.findByUserIdAndBookId(userId, bookId).orElseGet(UserBookProgressEntity::new);
            progress.setUser(em.getReference(BookLoreUserEntity.class, userId));
            progress.setBook(em.getReference(BookEntity.class, bookId));
            progress.setReadStatus(status);
            progress.setReadStatusModifiedTime(at);
            bookProgressRepository.save(progress);
        });
    }

    /** One that isn't on the phone. */
    private long addAnotherFile(BookFileType type) {
        return transactionTemplate.execute(_ -> {
            BookFileEntity other = BookFileEntity.builder().book(em.getReference(BookEntity.class, bookId)).fileName("Ulysses (illustrated)." + type.name().toLowerCase())
                    .fileSubPath("").isBookFormat(true).bookType(type).fileSizeKb(0L).initialHash("other").currentHash("other")
                    .addedOn(Instant.now()).build();
            em.persist(other);
            return other.getId();
        });
    }

    private void link() {
        linkService.linkNewBooks(settings);
    }

    private List<MoonSyncHistoryEntry> pull() {
        return controller.pullBook(bookId);
    }

    private MoonSyncHistoryEntry pullOne() {
        List<MoonSyncHistoryEntry> entries = pull();
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    private void saveSettings() {
        saveSettings(settings);
    }

    private void saveSettings(MoonSyncSettings saved) {
        Authentication before = SecurityContextHolder.getContext().getAuthentication();
        signIn(userId, true);
        appSettingService.updateSetting(AppSettingKey.MOON_SYNC_SETTINGS, saved);
        SecurityContextHolder.getContext().setAuthentication(before);
    }

    private void forgetState() {
        stateRepository.deleteAll();
    }

    private UserBookFileProgressEntity progress() {
        return progressRepository.findByUserIdAndBookFileId(userId, bookFileId).orElseThrow();
    }

    private UserBookProgressEntity bookProgress() {
        return bookProgressRepository.findByUserIdAndBookId(userId, bookId).orElseThrow();
    }

    private MoonSyncStateEntity state() {
        return stateRepository.findAll().getFirst();
    }

    private String cfi(String place) {
        String[] parts = place.split("[@#]");
        return converter.toCfi(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])).orElseThrow().cfi();
    }

    private float percent(String place) {
        return (float) converter.fraction(cfi(place)).orElseThrow() * 100;
    }

    /** A page of the reader from one place to another in the same file. */
    private String page(String from, String to) {
        String start = cfi(from);
        String end = cfi(to);
        int file = start.indexOf('!') + 1;
        assertThat(end).startsWith(start.substring(0, file));
        return start.substring(0, file) + "," + start.substring(file, start.length() - 1) + "," + end.substring(file);
    }

    private void restoreBook() throws IOException {
        try (InputStream book = getClass().getResourceAsStream("/moonsync/books/ulysses.epub")) {
            Files.write(file, book.readAllBytes());
        }
    }

    private FakeMoonStoreFactory factory() {
        return (FakeMoonStoreFactory) storeFactory;
    }

    private void signIn(long id, boolean admin) {
        BookLoreUser user = userRepository.findByIdWithDetails(id).map(userTransformer::toDTO).orElseThrow();
        user.getPermissions().setAdmin(admin);
        signIn(user);
    }

    private static void signIn(BookLoreUser user) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }
}
