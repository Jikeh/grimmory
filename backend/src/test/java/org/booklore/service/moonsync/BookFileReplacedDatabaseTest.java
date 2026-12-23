package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.MetadataUpdateContext;
import org.booklore.model.MetadataUpdateWrapper;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.MetadataPersistenceSettings;
import org.booklore.model.dto.settings.MetadataPersistenceSettings.FormatSettings;
import org.booklore.model.dto.settings.MetadataPersistenceSettings.SaveToOriginalFile;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MergeMetadataType;
import org.booklore.model.enums.MetadataReplaceMode;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.BookService;
import org.booklore.service.file.FileFingerprint;
import org.booklore.service.metadata.BookMetadataUpdater;
import org.booklore.service.metadata.MetadataManagementService;
import org.booklore.service.moonsync.matching.MoonMatchStrategy;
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
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which changes of a file on disk cost it its link. Each step runs in its own transaction, as in Grimmory, so nothing is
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
    private AppSettingService appSettingService;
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
        writeEpub();
        transactionTemplate.executeWithoutResult(_ -> {
            LibraryEntity library = LibraryEntity.builder().name("Replaced files").icon("book").watch(false).build();
            em.persist(library);
            LibraryPathEntity path = LibraryPathEntity.builder().library(library).path(directory.toString()).build();
            em.persist(path);
            BookLoreUserEntity user = BookLoreUserEntity.builder().username("replaced-files").passwordHash("-").name("reader")
                    .createdAt(LocalDateTime.now()).build();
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
                    .strategy(MoonMatchStrategy.FILE_NAME).confidence(1).matchedAt(Instant.now()).build());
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

    private void writeEpub() throws IOException {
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
                              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Dune</dc:title></metadata>
                              <manifest/><spine/>
                            </package>""").entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
    }

    private String storedHash() {
        return transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getCurrentHash());
    }
}
