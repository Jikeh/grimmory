package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.config.security.userdetails.KoreaderUserDetails;
import org.booklore.controller.MoonSyncController;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.progress.KoreaderProgress;
import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.dto.request.ReadProgressRequest;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.AuthorEntity;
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
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.repository.AppSettingsRepository;
import org.booklore.repository.MoonSyncHistoryRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserBookFileProgressRepository;
import org.booklore.repository.UserBookProgressRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.BookService;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.hardcover.HardcoverSyncService;
import org.booklore.service.koreader.KoreaderService;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.booklore.service.progress.ReadingProgressService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Moon+ sync through its facade, with Grimmory's own progress services on the real schema and Moon+'s folder in memory. The
 * positions are a phone's ({@code samples/device/ulysses.json}). Each step runs in its own transaction, as in Grimmory, so
 * nothing is rolled back at the end.
 */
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
abstract class MoonSyncDatabaseTest {

    static final String CHAPTER_START = "15@0#0";
    static final String PLACE = "15@0#24956";
    static final String LATER = "15@0#35533";
    static final String EVEN_LATER = "15@0#68204";
    static final String FAR_BACK = "5@0#0";
    /** What Moon+ calls itself in the catalog. */
    static final String MOON_USER_AGENT = "OPDS/Stanza iPhone/Aldiko/Moon+ Reader(Android)";
    /** Where Moon+ opens a book that it doesn't know. */
    static final String START = "0@0#0";
    /** Nowhere near the others. */
    static final String LONG_AGO = "8@0#0";
    /** Chapter 99 doesn't exist. */
    static final String NOWHERE = "99@0#0";
    static final Instant NOW = Instant.now();
    static final Instant YESTERDAY = NOW.minus(Duration.ofDays(1));
    static final Instant SOON = NOW.plusSeconds(60);
    static final Instant LATER_ON = NOW.plusSeconds(3600);
    static final Instant TOMORROW = NOW.plus(Duration.ofDays(1));

    @TempDir
    Path directory;

    @Autowired
    MoonSyncService moonSync;
    @Autowired
    MoonBookLinkService linkService;
    @Autowired
    MoonSyncHistory history;
    @Autowired
    MoonSyncController controller;
    @Autowired
    MoonStoreFactory storeFactory;
    @Autowired
    MoonFolderListing folderListing;
    @Autowired
    AppSettingService appSettingService;
    @Autowired
    AppSettingsRepository appSettingsRepository;
    @Autowired
    ReadingProgressService readingProgressService;
    @Autowired
    BookService bookService;
    @Autowired
    KoreaderService koreaderService;
    @Autowired
    UserRepository userRepository;
    @Autowired
    BookLoreUserTransformer userTransformer;
    @Autowired
    UserBookFileProgressRepository progressRepository;
    @Autowired
    UserBookProgressRepository bookProgressRepository;
    @Autowired
    MoonSyncStateRepository stateRepository;
    @Autowired
    MoonSyncHistoryRepository historyRepository;
    @Autowired
    ApplicationEventPublisher eventPublisher;
    @Autowired
    TransactionTemplate transactionTemplate;
    @MockitoBean
    HardcoverSyncService hardcover;
    /** What is planned for later doesn't run by itself. */
    @MockitoBean(name = "taskScheduler")
    TaskScheduler taskScheduler;
    /** To the browsers of whoever is logged in. */
    @MockitoBean
    SimpMessagingTemplate messaging;
    @PersistenceContext
    EntityManager em;

    final MutableClock drive = new MutableClock(NOW);
    final InMemoryMoonStore store = new InMemoryMoonStore(drive);
    final MoonSyncSettings settings = new MoonSyncSettings();
    Path file;
    /** Null for a PDF. */
    MoonCfiConverter converter;
    long libraryId;
    long userId;
    long otherUserId;
    long bookId;
    long bookFileId;

    @BeforeEach
    void setUp() throws IOException {
        file = directory.resolve(bookFileName());
        restoreBook();
        converter = SyncedBooks.typeOf(file) == BookFileType.PDF ? null : new MoonCfiConverter(SyncedBooks.read(file), MoonRenderMode.DEFAULT);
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
            BookFileEntity bookFile = BookFileEntity.builder().book(book).fileName(bookFileName()).fileSubPath("").isBookFormat(true)
                    .bookType(SyncedBooks.typeOf(file)).fileSizeKb(0L).initialHash("hash").currentHash("hash").addedOn(Instant.now()).build();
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
        setExact(settings.getProgress().getExactToGrimmory(), true);
        saveSettings();
        signIn(userId, false);
    }

    @AfterEach
    void cleanUp() {
        saveSettings(new MoonSyncSettings());
        Optional.ofNullable(appSettingsRepository.findByName(MoonDeviceId.NAME)).ifPresent(appSettingsRepository::delete);
        SecurityContextHolder.clearContext();
        transactionTemplate.executeWithoutResult(_ -> {
            em.createQuery("DELETE FROM KoreaderUserEntity k WHERE k.bookLoreUser.id = :id").setParameter("id", userId).executeUpdate();
            em.remove(em.find(BookLoreUserEntity.class, userId));
            em.remove(em.find(BookLoreUserEntity.class, otherUserId));
            em.remove(em.find(LibraryEntity.class, libraryId));
        });
    }

    // ---- Steps ----

    BookLoreUserEntity persistUser(String name, LibraryEntity library) {
        BookLoreUserEntity user = BookLoreUserEntity.builder().username(name).passwordHash("-").name("reader")
                .createdAt(LocalDateTime.now()).libraries(new HashSet<>(List.of(library))).build();
        user.setPermissions(UserPermissionsEntity.builder().user(user).build());
        em.persist(user);
        return user;
    }

    /** Both sides are at one place, and know it. */
    void synced(String place) {
        moonIsAt(place, 33.8, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Long ago, so what comes next isn't the first sync, in which places that are apart are asked about. */
    void bothWereAtTheSamePlace() {
        Instant longAgo = NOW.minus(Duration.ofDays(20));
        grimmoryIsAt(cfi(LONG_AGO), percent(LONG_AGO), longAgo);
        moonIsAt(LONG_AGO, percent(LONG_AGO), longAgo);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.ALREADY_THERE);
    }

    void moonIsAt(String place, double percent, Instant at) {
        moonIsAt(bookFileName(), place, percent, at);
    }

    void moonIsAt(String moonFileName, String place, double percent, Instant at) {
        drive.advance(Duration.between(drive.instant(), at));
        store.write(moonFileName + ".po", ("1738611943423*" + place + ":" + percent + "%").getBytes(UTF_8));
        // Getting from the phone to Grimmory takes longer than the listing counts as the latest one.
        folderListing.forget();
    }

    void grimmoryIsAt(String position, float percent, Instant at) {
        grimmoryIsAt(bookFileId, position, percent, at);
    }

    void grimmoryIsAt(long fileId, String position, float percent, Instant at) {
        readingProgressService.updateFileProgress(userId, bookId, new BookFileProgress(fileId, position, null, percent, null, null), at);
        // Also when it goes back in time.
        transactionTemplate.executeWithoutResult(_ -> progressRepository.findByUserIdAndBookFileId(userId, fileId).orElseThrow().setLastReadTime(at));
        clearInvocations(hardcover);
    }

    /** @param share how far into the book, from 0 to 1 */
    void inKoreader(String pointer, float share) {
        KoreaderUserDetails device = new KoreaderUserDetails("pulling", "-", true, userId, List.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(device, null, List.of()));
        koreaderService.saveProgress("hash", KoreaderProgress.builder().document("hash").progress(pointer).percentage(share).device("KOReader").device_id("1").build());
        signIn(userId, false);
    }

    void setStatus(ReadStatus status, Instant at) {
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
    long addAnotherFile(BookFileType type) {
        return addFile("Ulysses (illustrated)." + type.name().toLowerCase(), type);
    }

    /** One that can be on the phone. */
    long addFile(String name, BookFileType type) {
        return transactionTemplate.execute(_ -> {
            BookFileEntity added = BookFileEntity.builder().book(em.getReference(BookEntity.class, bookId)).fileName(name)
                    .fileSubPath("").isBookFormat(true).bookType(type).fileSizeKb(0L).initialHash(name).currentHash(name).addedOn(Instant.now()).build();
            em.persist(added);
            return added.getId();
        });
    }

    void link() {
        linkService.linkNewBooks(settings);
    }

    List<MoonSyncHistoryEntry> pull() {
        return controller.pullBook(bookId);
    }

    List<MoonSyncHistoryEntry> sync() {
        return controller.syncBook(bookId);
    }

    MoonSyncHistoryEntry pullOne() {
        List<MoonSyncHistoryEntry> entries = pull();
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    /** Only the switch for the book's format: those for the others mustn't matter to it. */
    void setExact(MoonSyncSettings.Formats formats, boolean on) {
        switch (SyncedBooks.typeOf(file)) {
            case EPUB -> formats.setEpub(on);
            case PDF -> formats.setPdf(on);
            default -> formats.setMobi(on);
        }
    }

    void saveSettings() {
        saveSettings(settings);
    }

    void saveSettings(MoonSyncSettings saved) {
        Authentication before = SecurityContextHolder.getContext().getAuthentication();
        signIn(userId, true);
        appSettingService.updateSetting(AppSettingKey.MOON_SYNC_SETTINGS, saved);
        SecurityContextHolder.getContext().setAuthentication(before);
    }

    void forgetState() {
        stateRepository.deleteAll();
    }

    UserBookFileProgressEntity progress() {
        return progressRepository.findByUserIdAndBookFileId(userId, bookFileId).orElseThrow();
    }

    UserBookProgressEntity bookProgress() {
        return bookProgressRepository.findByUserIdAndBookId(userId, bookId).orElseThrow();
    }

    MoonSyncStateEntity state() {
        return stateRepository.findAll().getFirst();
    }

    String cfi(String place) {
        String[] parts = place.split("[@#]");
        return converter.toCfi(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])).orElseThrow().cfi();
    }

    float percent(String place) {
        return (float) converter.fraction(cfi(place)).orElseThrow() * 100;
    }

    /** A page of the reader from one place to another in the same file. */
    String page(String from, String to) {
        String start = cfi(from);
        String end = cfi(to);
        int file = start.indexOf('!') + 1;
        assertThat(end).startsWith(start.substring(0, file));
        return start.substring(0, file) + "," + start.substring(file, start.length() - 1) + "," + end.substring(file);
    }

    /** The name that the scenarios' book can have on the phone as a download from Grimmory's catalog: a test book's is like that already. */
    String downloadName() {
        return bookFileName().startsWith("TEST - ") ? bookFileName() : "TEST - " + bookFileName();
    }

    /** Gives the book the title and author that make {@link #downloadName}, and its file another name. */
    void nameForDownload() {
        String downloaded = downloadName();
        int end = downloaded.lastIndexOf('.');
        nameHere(downloaded.substring(0, end) + " (1922)" + downloaded.substring(end), "TEST", downloaded.substring("TEST - ".length(), end));
    }

    /** Grimmory's file and its metadata. */
    void nameHere(String fileName, String title, String author) {
        transactionTemplate.executeWithoutResult(_ -> {
            em.find(BookFileEntity.class, bookFileId).setFileName(fileName);
            BookMetadataEntity metadata = em.find(BookMetadataEntity.class, bookId);
            metadata.setTitle(title);
            // Authors stay when a scenario is over, and the database finds one in other letter case, too.
            AuthorEntity known = em.createQuery("SELECT a FROM AuthorEntity a WHERE a.name = :name", AuthorEntity.class).setParameter("name", author)
                    .getResultStream().findFirst().orElseGet(AuthorEntity::new);
            known.setName(author);
            metadata.setAuthors(new ArrayList<>(List.of(known)));
        });
        try {
            // What finds the places in it still reads the old one.
            Files.copy(file, file.resolveSibling(fileName));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String bookFileName() {
        return "Ulysses.epub";
    }

    void restoreBook() throws IOException {
        writeUlysses(file);
    }

    /** Next to another file of the book, as {@code Ulysses.epub}. */
    long addUlysses() throws IOException {
        writeUlysses(directory.resolve("Ulysses.epub"));
        return addFile("Ulysses.epub", BookFileType.EPUB);
    }

    private static void writeUlysses(Path epub) throws IOException {
        try (InputStream book = MoonSyncDatabaseTest.class.getResourceAsStream("/moonsync/books/ulysses.epub")) {
            Files.write(epub, book.readAllBytes());
        }
    }

    /** As Grimmory's reader does. */
    void readPage(long readerId, long fileId, String page, float percent) {
        signIn(readerId, false);
        ReadProgressRequest request = new ReadProgressRequest();
        request.setBookId(bookId);
        request.setFileProgress(new BookFileProgress(fileId, page, null, percent, null, null));
        readingProgressService.updateReadProgress(request);
        signIn(userId, false);
    }

    /** Reads some pages, up to a place, and stops. */
    void readOnTo(String place) {
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(userId, bookFileId, cfi(place), percent(place));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    void setTitle(String title) {
        transactionTemplate.executeWithoutResult(_ -> em.find(BookMetadataEntity.class, bookId).setTitle(title));
    }

    /** What Moon+ calls each of the book's files; null for one that isn't linked. */
    List<String> linkedTo() {
        return controller.getBookLinks(bookId).stream().map(MoonBookLink::moonFileName).toList();
    }

    /** Another book in the same library. Within a transaction. */
    long persistTwin(String fileName, String title) {
        BookEntity book = em.find(BookEntity.class, bookId);
        BookEntity twin = BookEntity.builder().library(book.getLibrary()).libraryPath(book.getLibraryPath()).addedOn(Instant.now()).deleted(false)
                .bookFiles(new HashSet<>()).build();
        em.persist(twin);
        em.persist(BookMetadataEntity.builder().book(twin).bookId(twin.getId()).title(title).build());
        em.persist(BookFileEntity.builder().book(twin).fileName(fileName).fileSubPath("twin").isBookFormat(true).bookType(BookFileType.EPUB)
                .fileSizeKb(0L).initialHash("twin").currentHash("twin").addedOn(Instant.now()).build());
        return twin.getId();
    }

    /** With Moon+, from the catalog. */
    void download() {
        download(MOON_USER_AGENT);
    }

    void download(String userAgent) {
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, bookFileId, userAgent));
    }

    void downloadAndSync() {
        download();
        runPlanned(Duration.ZERO);
    }

    /** Lets reading plan a sync, for {@link #runPlanned}. */
    void planSyncs() {
        doReturn(mock(ScheduledFuture.class)).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        clearInvocations(taskScheduler);
    }

    /** Runs what was planned last, which has to be after this long, with nobody logged in. */
    void runPlanned(Duration after) {
        ArgumentCaptor<Runnable> run = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Instant> at = ArgumentCaptor.forClass(Instant.class);
        verify(taskScheduler, atLeastOnce()).schedule(run.capture(), at.capture());
        assertThat(Duration.between(Instant.now(), at.getValue())).isCloseTo(after, Duration.ofSeconds(4));
        SecurityContextHolder.clearContext();
        run.getValue().run();
        signIn(userId, false);
    }

    FakeMoonStoreFactory factory() {
        return (FakeMoonStoreFactory) storeFactory;
    }

    void signIn(long id, boolean admin) {
        BookLoreUser user = userRepository.findByIdWithDetails(id).map(userTransformer::toDTO).orElseThrow();
        user.getPermissions().setAdmin(admin);
        signIn(user);
    }

    static void signIn(BookLoreUser user) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }
}
