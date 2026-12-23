package org.booklore.service.moonsync;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.booklore.BookloreApplication;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.file.FileFingerprint;
import org.booklore.service.moonsync.matching.MoonMatchStrategy;
import org.booklore.service.watcher.BookFileTransactionalHandler;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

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
        file = Files.writeString(directory.resolve("Dune.epub"), "the book as it was added");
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

    /** As when authors are merged: the files are written one by one, and all the hashes are stored at the end. */
    @Test
    void aFileGrimmoryWritesInALongTransactionKeepsItsLink() throws Exception {
        CompletableFuture<Void> watching = transactionTemplate.execute(_ -> {
            grimmoryWrites("with other authors");
            CompletableFuture<Void> seen = CompletableFuture.runAsync(() -> watcher.handleNewBookFile(libraryId, file));
            assertThat(seen).as("waits for the transaction").failsWithin(2, TimeUnit.SECONDS);
            grimmoryWrites("with other authors, merged twice");
            return seen;
        });
        watching.get(30, TimeUnit.SECONDS);

        assertThat(matchRepository.findByUserIdOrderByMoonFileName(userId)).hasSize(1);
        assertThat(storedHash()).isEqualTo(FileFingerprint.generateHash(file));
    }

    private void grimmoryWrites(String content) {
        try {
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        em.find(BookFileEntity.class, bookFileId).setCurrentHash(FileFingerprint.generateHash(file));
        em.flush();
    }

    private String storedHash() {
        return transactionTemplate.execute(_ -> em.find(BookFileEntity.class, bookFileId).getCurrentHash());
    }
}
