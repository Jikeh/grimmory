package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.MetadataUpdateContext;
import org.booklore.model.MetadataUpdateWrapper;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.LibraryFile;
import org.booklore.model.dto.settings.MetadataPersistenceSettings;
import org.booklore.model.dto.settings.MetadataPersistenceSettings.FormatSettings;
import org.booklore.model.dto.settings.MetadataPersistenceSettings.SaveToOriginalFile;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MergeMetadataType;
import org.booklore.model.enums.MetadataReplaceMode;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.BookService;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.file.FileFingerprint;
import org.booklore.service.fileprocessor.BookFileProcessorRegistry;
import org.booklore.service.metadata.BookMetadataUpdater;
import org.booklore.service.metadata.MetadataManagementService;
import org.booklore.service.moonsync.matching.MoonMatchStrategy;
import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.booklore.service.watcher.BookFileTransactionalHandler;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Which changes of a file on disk cost it its link, and linking while files are being changed. Each step runs in its own transaction, as in Grimmory, so nothing is
 * rolled back at the end.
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
class BookFileReplacedDatabaseTest {

    @TempDir
    private Path directory;

    @Autowired
    private BookFileTransactionalHandler watcher;
    @Autowired
    private BookMetadataUpdater metadataUpdater;
    @Autowired
    private MetadataManagementService metadataManagementService;
    @Autowired
    private BookService bookService;
    @Autowired
    private BookFileProcessorRegistry processors;
    @Autowired
    private AppSettingService appSettingService;
    @Autowired
    private MoonBookLinkService linkService;
    @Autowired
    private MoonStoreFactory storeFactory;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    @Autowired
    private MoonBookMatchRepository matchRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @PersistenceContext
    private EntityManager em;

    private Path file;
    private long libraryId;
    private long userId;
    private long bookFileId;

    @BeforeEach
    void setUp() throws IOException {
        file = directory.resolve("Dune.epub");
        writeEpub("Dune");
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = LibraryEntity.builder().name("Replaced files").icon("book").watch(false).build();
            em.persist(library);
            LibraryPathEntity path = LibraryPathEntity.builder().library(library).path(directory.toString()).build();
            em.persist(path);
            BookLoreUserEntity user = BookLoreUserEntity.builder().username("replaced-files").passwordHash("-").name("reader")
                    .createdAt(LocalDateTime.now()).libraries(new HashSet<>(List.of(library))).build();
            user.setPermissions(UserPermissionsEntity.builder().user(user).build());
            em.persist(user);
            BookEntity book = BookEntity.builder().library(library).libraryPath(path).addedOn(Instant.now()).deleted(false)
                    .bookFiles(new HashSet<>()).build();
            em.persist(book);
            em.persist(BookMetadataEntity.builder().book(book).bookId(book.getId()).title("Dune").publisher("Ace Books").build());
            String hash = FileFingerprint.generateHash(file);
            BookFileEntity bookFile = BookFileEntity.builder().book(book).fileName("Dune.epub").fileSubPath("").isBookFormat(true)
                    .bookType(BookFileType.EPUB).fileSizeKb(0L).initialHash(hash).currentHash(hash).addedOn(Instant.now()).build();
            em.persist(bookFile);
            em.persist(MoonBookMatchEntity.builder().userId(user.getId()).bookFile(bookFile).moonFileName("Dune.epub")
                    .strategy(MoonMatchStrategy.FILE_NAME).confidence(1).matchedAt(Instant.now()).contentHash(hash).build());
            libraryId = library.getId();
            userId = user.getId();
            bookFileId = bookFile.getId();
        });
    }

    @AfterEach
    void cleanUp() {
        transactionTemplate.executeWithoutResult(_ -> {
            em.remove(em.find(BookLoreUserEntity.class, userId));
            em.remove(em.find(LibraryEntity.class, libraryId));
        });
    }

    @Test
    void aFileReplacedFromOutsideLosesItsLink() throws IOException {
        Files.writeString(file, "another book");

        watcher.handleNewBookFile(libraryId, file);

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).isEmpty();
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    @Test
    void aReplacedFileIsLinkedAgainAsANewOne() throws IOException {
        moonHas("Dune.epub.po");
        long oldLink = matchRepository.findByUserIdOrderByMoonFileName(userId).getFirst().getId();
        Files.writeString(file, "another edition");
        watcher.handleNewBookFile(libraryId, file);

        linkService.linkNewBooks(settings());

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).extracting(MoonBookMatchEntity::getId)
                .hasSize(1).doesNotContain(oldLink);
    }

    /** Overwritten in place, which the watcher doesn't see: the scan finds it only after the book was linked. */
    @Test
    void aLinkMadeAfterTheFileWasReplacedStaysWhenThatIsNoticed() throws IOException {
        moonHas("Dune.epub.po");
        unlink();
        Files.writeString(file, "another edition");
        linkService.linkNewBooks(settings());

        watcher.handleNewBookFile(libraryId, file);
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
        assertThat(linkedFiles()).containsExactly(bookFileId);

        Files.writeString(file, "yet another edition");
        watcher.handleNewBookFile(libraryId, file);
        assertThat(linkedFiles()).isEmpty();
    }

    /** The watcher doesn't see it, and after Grimmory wrote into the file too, a scan can't tell any more. */
    @Test
    void aFileOverwrittenInPlaceLosesItsLinkWhenGrimmoryWritesIntoIt() throws IOException {
        Files.writeString(file, "another book");

        transactionTemplate.executeWithoutResult(_ ->
                metadataManagementService.consolidateMetadata(MergeMetadataType.publishers, List.of("Ace"), List.of("Ace Books")));

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).isEmpty();
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    @Test
    void itLosesItsLinkAlsoWhenThatJobFailsAndIsRolledBack() throws IOException {
        Files.writeString(file, "another book");

        transactionTemplate.executeWithoutResult(status -> {
            metadataManagementService.consolidateMetadata(MergeMetadataType.publishers, List.of("Ace"), List.of("Ace Books"));
            status.setRollbackOnly();
        });

        assertThat(linkedFiles()).isEmpty();
    }

    @Test
    void aFileOverwrittenInPlaceLosesItsLinkWhenItIsSavedInTheViewer() throws IOException {
        long bookId = transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getBook().getId());
        Files.writeString(file, "another book");

        bookService.replaceBookContent(bookId, null, new ByteArrayInputStream("another book, with my annotations".getBytes(UTF_8)));

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).isEmpty();
    }

    /** What merging authors or publishers does to every book it changes, until it is done with all of them. */
    @Test
    void linkingDoesNotWaitForABookThatIsBeingChanged() {
        long emmaId = addBook("Emma");
        moonHas("Dune.epub.po", "Emma.epub.po");
        unlink();

        transactionTemplate.executeWithoutResult(_ -> {
            em.createQuery("UPDATE BookFileEntity f SET f.currentHash = 'changing' WHERE f.id = :id").setParameter("id", bookFileId).executeUpdate();
            assertThat(CompletableFuture.runAsync(() -> linkService.linkNewBooks(settings()))).succeedsWithin(20, TimeUnit.SECONDS);
        });

        assertThat(linkedFiles()).containsExactly(emmaId);
        assertThat(linkService.overview(settings()).unlinked()).containsExactly(new UnlinkedMoonBook("Dune.epub", Reason.BUSY));
        linkService.linkNewBooks(settings());
        assertThat(linkedFiles()).containsExactly(bookFileId, emmaId);
    }

    /** A scan runs in one transaction. A replaced file it finds at the start mustn't keep other books from being linked. */
    @Test
    void linkingDoesNotWaitForAScanThatFoundAReplacedFile() {
        long emmaId = addBook("Emma");
        moonHas("Dune.epub.po", "Emma.epub.po");

        transactionTemplate.executeWithoutResult(_ -> {
            eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));
            assertThat(CompletableFuture.runAsync(() -> linkService.linkNewBooks(settings()))).succeedsWithin(20, TimeUnit.SECONDS);
        });

        assertThat(linkedFiles()).containsExactly(emmaId);
    }

    /** A library with a book per folder doesn't look the file up first: it goes straight to the file's processor. */
    @Test
    void aFileReplacedFromOutsideInALibraryWithABookPerFolderLosesItsLink() throws IOException {
        long otherFileId = addAudiobook();
        writeEpub("Another book");

        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = em.find(LibraryEntity.class, libraryId);
            processors.getProcessorOrThrow(BookFileType.EPUB).processFile(LibraryFile.builder()
                    .libraryEntity(library).libraryPathEntity(em.find(BookFileEntity.class, bookFileId).getBook().getLibraryPath())
                    .fileSubPath("").fileName("Dune.epub").bookFileType(BookFileType.EPUB).build());
        });

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).isEmpty();
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
        assertThat(storedHash(otherFileId)).as("the primary file, which didn't change").isEqualTo("audio");
    }

    /** Sidecar import and the refresh of a library's metadata update every book of a library in one transaction. */
    @Test
    void aFileWhoseMetadataIsUpdatedInALongTransactionKeepsItsLinkAndBlocksNobody() throws Exception {
        whileGrimmoryWrites(() -> metadataUpdater.setBookMetadata(MetadataUpdateContext.builder()
                .bookEntity(em.find(BookFileEntity.class, bookFileId).getBook())
                .metadataUpdateWrapper(MetadataUpdateWrapper.builder().metadata(BookMetadata.builder().title("Dune, revised").build()).build())
                .replaceMode(MetadataReplaceMode.REPLACE_WHEN_PROVIDED).build()),
                watching -> assertThat(watching).succeedsWithin(10, TimeUnit.SECONDS));

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).hasSize(1);
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    /** Merging publishers (or authors, series, …) stores each hash right away, which locks the book until the end. */
    @Test
    void aFileWhosePublisherIsMergedKeepsItsLink() throws Exception {
        whileGrimmoryWrites(() -> metadataManagementService.consolidateMetadata(MergeMetadataType.publishers, List.of("Ace"), List.of("Ace Books")),
                watching -> assertThat(watching).as("waits to store the hash").failsWithin(2, TimeUnit.SECONDS));

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).hasSize(1);
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "epub")
    void aFileSavedInGrimmorysViewerKeepsItsLink(String bookType) throws IOException {
        long bookId = transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getBook().getId());

        bookService.replaceBookContent(bookId, bookType, new ByteArrayInputStream("with my annotations".getBytes(UTF_8)));
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
        watcher.handleNewBookFile(libraryId, file);

        assertThat(file).hasContent("with my annotations");
        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).hasSize(1);
    }

    /** Merging authors or publishers can keep it locked for minutes. The book is saved all the same. */
    @Test
    void savingInTheViewerDoesNotWaitForAJobThatIsChangingTheBook() {
        long bookId = transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getBook().getId());

        transactionTemplate.executeWithoutResult(_ -> {
            em.createQuery("UPDATE BookFileEntity f SET f.fileSizeKb = 1 WHERE f.id = :id").setParameter("id", bookFileId).executeUpdate();
            assertThat(CompletableFuture.runAsync(() -> {
                try {
                    bookService.replaceBookContent(bookId, null, new ByteArrayInputStream("with my annotations".getBytes(UTF_8)));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            })).succeedsWithin(20, TimeUnit.SECONDS);
        });

        assertThat(file).hasContent("with my annotations");
        watcher.handleNewBookFile(libraryId, file);
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
        assertThat(linkedFiles()).containsExactly(bookFileId);
    }

    @Test
    void aBookUploadedSlowlyByTheViewerIsNeverSeenHalf() throws IOException {
        long bookId = transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getBook().getId());
        byte[] before = Files.readAllBytes(file);
        InputStream content = new ByteArrayInputStream("with my annotations".getBytes(UTF_8));
        AtomicInteger pieces = new AtomicInteger();
        // Not a FilterInputStream or the like: those can hand over everything at once.
        InputStream slow = new InputStream() {
            @Override
            public int read() throws IOException {
                return content.read();
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(file).hasBinaryContent(before);
                pieces.incrementAndGet();
                return content.read(buffer, offset, Math.min(length, 5));
            }
        };

        bookService.replaceBookContent(bookId, null, slow);

        assertThat(pieces).hasValueGreaterThan(3);
        assertThat(file).hasContent("with my annotations");
        assertThat(directory).isDirectoryContaining(path -> path.equals(file)).isDirectoryNotContaining(path -> !path.equals(file));
    }

    @Test
    void anUploadThatBreaksOffLeavesTheBookAsItWas() throws IOException {
        long bookId = transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getBook().getId());
        byte[] before = Files.readAllBytes(file);
        InputStream broken = new InputStream() {
            private int sent;

            @Override
            public int read() throws IOException {
                if (sent++ >= 10) {
                    throw new IOException("connection lost");
                }
                return 'x';
            }
        };

        assertThatThrownBy(() -> bookService.replaceBookContent(bookId, null, broken)).isInstanceOf(IOException.class);

        assertThat(file).hasBinaryContent(before);
        assertThat(directory).isDirectoryNotContaining(path -> !path.equals(file));
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    /**
     * Runs the job in a transaction that goes on for a while. Before it ends, the watcher notices the file.
     *
     * @param duringTheJob what must hold for the watcher before the transaction ends
     */
    private void whileGrimmoryWrites(Runnable job, Consumer<CompletableFuture<Void>> duringTheJob) throws Exception {
        String before = FileFingerprint.generateHash(file);
        MetadataPersistenceSettings settings = appSettingService.getAppSettings().getMetadataPersistenceSettings();
        try {
            saveSettings(MetadataPersistenceSettings.builder()
                    .saveToOriginalFile(SaveToOriginalFile.builder().epub(new FormatSettings(true, 100)).build()).build());
            CompletableFuture<Void> watching = transactionTemplate.execute(_ -> {
                job.run();
                assertThat(FileFingerprint.generateHash(file)).as("the file was written").isNotEqualTo(before);
                CompletableFuture<Void> watcherRun = CompletableFuture.runAsync(() -> watcher.handleNewBookFile(libraryId, file));
                duringTheJob.accept(watcherRun);
                return watcherRun;
            });
            watching.get(30, TimeUnit.SECONDS);
        } finally {
            saveSettings(settings);
        }
    }

    private void saveSettings(MetadataPersistenceSettings settings) {
        BookLoreUser admin = new BookLoreUser();
        admin.setUsername("admin");
        admin.setPermissions(new BookLoreUser.UserPermissions());
        admin.getPermissions().setAdmin(true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(admin, null, List.of()));
        try {
            appSettingService.updateSetting(AppSettingKey.METADATA_PERSISTENCE_SETTINGS, settings);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void moonHas(String... names) {
        InMemoryMoonStore store = new InMemoryMoonStore(Clock.systemUTC());
        for (String name : names) {
            store.write(name, "1784316601912*0@0#0:1%".getBytes(UTF_8));
        }
        ((FakeMoonStoreFactory) storeFactory).store = store;
        ((FakeMoonStoreFactory) storeFactory).failure = null;
    }

    private MoonSyncSettings settings() {
        MoonSyncSettings settings = new MoonSyncSettings();
        settings.getConnection().setEnabled(true);
        settings.getConnection().setLinkedUserId(userId);
        settings.getConnection().setDriveFolderId("folder of " + userId);
        return settings;
    }

    private void unlink() {
        matchRepository.deleteAll(matchRepository.findByUserIdOrderByMoonFileName(userId));
    }

    private List<Long> linkedFiles() {
        return matchRepository.findByUserIdOrderByMoonFileName(userId).stream().map(match -> match.getBookFile().getId()).toList();
    }

    private long addBook(String title) {
        return transactionTemplate.execute(_ -> {
            LibraryEntity library = em.find(LibraryEntity.class, libraryId);
            BookEntity book = BookEntity.builder().library(library).libraryPath(em.find(BookFileEntity.class, bookFileId).getBook().getLibraryPath())
                    .addedOn(Instant.now()).deleted(false).bookFiles(new HashSet<>()).build();
            em.persist(book);
            em.persist(BookMetadataEntity.builder().book(book).bookId(book.getId()).title(title).build());
            BookFileEntity bookFile = BookFileEntity.builder().book(book).fileName(title + ".epub").fileSubPath("").isBookFormat(true)
                    .bookType(BookFileType.EPUB).fileSizeKb(0L).initialHash(title).currentHash(title).addedOn(Instant.now()).build();
            em.persist(bookFile);
            return bookFile.getId();
        });
    }

    /** Another file of the book, which comes first in the order of formats. */
    private long addAudiobook() {
        return transactionTemplate.execute(_ -> {
            BookEntity book = em.find(BookFileEntity.class, bookFileId).getBook();
            book.getLibrary().setFormatPriority(List.of(BookFileType.AUDIOBOOK, BookFileType.EPUB));
            BookFileEntity audiobook = BookFileEntity.builder().book(book).fileName("Dune.m4b").fileSubPath("").isBookFormat(true)
                    .bookType(BookFileType.AUDIOBOOK).fileSizeKb(0L).initialHash("audio").currentHash("audio").addedOn(Instant.now()).build();
            em.persist(audiobook);
            return audiobook.getId();
        });
    }

    private void writeEpub(String title) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> entry : Map.of(
                    "META-INF/container.xml", """
                            <?xml version="1.0"?>
                            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                              <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                            </container>""",
                    "book.opf", """
                            <?xml version="1.0"?>
                            <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>%s</dc:title></metadata>
                              <manifest/><spine/>
                            </package>""".formatted(title)).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
    }

    private String storedHash() {
        return storedHash(bookFileId);
    }

    private String storedHash(long id) {
        return transactionTemplate.execute(_ -> em.find(BookFileEntity.class, id).getCurrentHash());
    }
}
