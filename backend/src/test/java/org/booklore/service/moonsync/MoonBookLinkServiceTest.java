package org.booklore.service.moonsync;

import org.booklore.mapper.MoonBookLinkMapper;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryPathEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonNameMatch;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.BookRepository;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.repository.MoonPdfHighlightRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.book.BookAccessService;
import org.booklore.service.file.FileFingerprint;
import org.booklore.service.moonsync.matching.MoonMatches.Reason;
import org.booklore.service.moonsync.store.FakeMoonStoreFactory;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** What can't be shown against the database: things that happen while books are being linked. */
@ExtendWith(MockitoExtension.class)
class MoonBookLinkServiceTest {

    private static final long USER = 7;

    @Mock private MoonBookMatchRepository matchRepository;
    @Mock private DeletedHighlights deletedHighlights;
    @Mock private BookRepository bookRepository;
    @Mock private BookFileRepository bookFileRepository;
    @Mock private UserRepository userRepository;
    @Mock private BookLoreUserTransformer userTransformer;
    @Mock private BookAccessService bookAccessService;
    @Mock private MoonBookLinkMapper linkMapper;
    @Mock private MoonSyncStateRepository stateRepository;
    @Mock private MoonHighlightRepository highlightRepository;
    @Mock private MoonPdfHighlightRepository pdfHighlightRepository;
    @Mock private MoonSyncHistory history;
    @Mock private MoonWarningService warnings;
    @Mock private MoonDownloads downloads;
    @Mock private MoonMadeFiles madeFiles;
    @Mock private MoonNews news;
    @Mock private AnnotationService annotationService;
    @Mock private MoonPdfHighlightService pdfHighlightService;
    @Mock private PlatformTransactionManager transactionManager;

    private final InMemoryMoonStore store = new InMemoryMoonStore(Clock.systemUTC());
    private final FakeMoonStoreFactory google = new FakeMoonStoreFactory(store);
    private final MoonSyncSettings settings = new MoonSyncSettings();
    private MoonBookLinkService service;

    @BeforeEach
    void setUp() {
        settings.getConnection().setEnabled(true);
        settings.getConnection().setLinkedUserId(USER);
        settings.getConnection().setDriveFolderId("folder");
        lenient().when(userRepository.findByIdWithDetails(USER)).thenReturn(Optional.of(new BookLoreUserEntity()));
        lenient().when(userTransformer.toDTO(any())).thenReturn(new BookLoreUser());
        lenient().when(bookAccessService.isAccessible(any(), any())).thenReturn(true);
        lenient().when(madeFiles.madeFor(USER)).thenReturn(_ -> null);
        lenient().when(matchRepository.findByUserIdAndBookFileId(anyLong(), anyLong())).thenReturn(Optional.empty());
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(anyLong()))
                .thenAnswer(call -> Optional.of(book(call.getArgument(0), "A book").getBookFiles().iterator().next()));
        service = new MoonBookLinkService(new MoonFolderListing(google), matchRepository, bookRepository, bookFileRepository,
                userRepository, userTransformer, bookAccessService, new TransactionTemplate(transactionManager), linkMapper, stateRepository, highlightRepository, pdfHighlightRepository,
                deletedHighlights, history, warnings, downloads, madeFiles, news, annotationService, pdfHighlightService);
    }

    @Test
    void aBookFileDeletedOrLockedWhileLinkingCostsOnlyItsOwnLink() {
        lenient().when(bookRepository.findAllWithMetadata()).thenReturn(List.of(book(1, "Dune"), book(2, "Emma"), book(3, "Ivanhoe"), book(4, "Kim")));
        for (String title : List.of("Dune", "Emma", "Ivanhoe", "Kim")) {
            store.write(title + ".epub.po", "1".getBytes(UTF_8));
        }
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(1L)).thenReturn(Optional.empty());
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(2L)).thenThrow(new CannotAcquireLockException("locked"));
        List<Long> stored = new ArrayList<>();
        lenient().when(matchRepository.saveAndFlush(any())).thenAnswer(call -> {
            MoonBookMatchEntity match = call.getArgument(0);
            if (match.getBookFile().getId() == 3) {
                throw new DataIntegrityViolationException("the user is gone");
            }
            stored.add(match.getBookFile().getId());
            return match;
        });

        service.linkNewBooks(settings);

        assertThat(stored).containsExactly(4L);
        assertThat(service.overview(settings).unlinked()).contains(new UnlinkedMoonBook("Dune.epub", Reason.NO_CANDIDATE),
                new UnlinkedMoonBook("Emma.epub", Reason.BUSY), new UnlinkedMoonBook("Ivanhoe.epub", Reason.BUSY));
    }

    @Test
    void aLinkThatCannotBeUndoneStopsNobodyElse() {
        BookEntity first = book(1, "Naruto");
        lenient().when(bookRepository.findAllWithMetadata()).thenReturn(List.of(first, book(2, "Naruto_2"), book(3, "Emma")));
        MoonBookMatchEntity wrong = MoonBookMatchEntity.builder().userId(USER).bookFile(first.getBookFiles().iterator().next())
                .moonFileName("Naruto_2.epub").matchedBy(MoonNameMatch.NUMBER_IGNORED).build();
        lenient().when(matchRepository.findByUserIdOrderByMoonFileName(USER)).thenReturn(List.of(wrong));
        lenient().when(matchRepository.findByUserIdAndBookFileId(USER, 1L)).thenReturn(Optional.of(wrong));
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(1L)).thenThrow(new CannotAcquireLockException("locked"));
        store.write("Naruto_2.epub.po", "1".getBytes(UTF_8));
        store.write("Emma.epub.po", "1".getBytes(UTF_8));
        List<String> stored = new ArrayList<>();
        lenient().when(matchRepository.saveAndFlush(any())).thenAnswer(call -> {
            MoonBookMatchEntity match = call.getArgument(0);
            stored.add(match.getMoonFileName());
            return match;
        });

        service.linkNewBooks(settings);

        verify(bookFileRepository).findAndLockWithoutWaiting(1L);
        verify(matchRepository, never()).delete(any());
        assertThat(stored).contains("Emma.epub");
    }

    @Test
    void linkingInTheBackgroundKeepsNobodyWaitingAndTheOverviewSaysSo() throws Exception {
        CountDownLatch matching = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        lenient().when(bookRepository.findAllWithMetadata()).thenAnswer(_ -> {
            matching.countDown();
            assertThat(goOn.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        store.write("Dune.epub.po", "1".getBytes(UTF_8));

        service.linkNewBooksInBackground(settings);
        assertThat(matching.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(service.overview(settings)).isEqualTo(MoonLinkOverview.LINKING);
        goOn.countDown();

        assertThat(overviewWhenLinked().unlinked()).containsExactly(new UnlinkedMoonBook("Dune.epub", Reason.NO_CANDIDATE));
    }

    @Test
    void aBookFileThatCannotBeReadIsLinkedAllTheSameAndStopsNobodyElse(@TempDir Path directory) throws IOException {
        BookEntity unreadable = book(1, "Dune");
        unreadable.setLibraryPath(null);
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(1L)).thenReturn(Optional.of(unreadable.getBookFiles().iterator().next()));
        BookEntity emma = book(2, "Emma");
        emma.getLibraryPath().setPath(directory.toString());
        Files.writeString(directory.resolve("Emma.epub"), "Emma");
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(2L)).thenReturn(Optional.of(emma.getBookFiles().iterator().next()));
        lenient().when(bookRepository.findAllWithMetadata()).thenReturn(List.of(unreadable, emma));
        store.write("Dune.epub.po", "1".getBytes(UTF_8));
        store.write("Emma.epub.po", "1".getBytes(UTF_8));
        List<MoonBookMatchEntity> stored = new ArrayList<>();
        lenient().when(matchRepository.saveAndFlush(any())).thenAnswer(call -> {
            stored.add(call.getArgument(0));
            return call.getArgument(0);
        });

        service.linkNewBooks(settings);

        assertThat(stored).extracting(MoonBookMatchEntity::getMoonFileName, MoonBookMatchEntity::getContentHash).containsExactlyInAnyOrder(
                tuple("Dune.epub", null), tuple("Emma.epub", FileFingerprint.generateHash(directory.resolve("Emma.epub"))));
    }

    @Test
    void turningSyncOffEndsTheLinkingUnderWay() throws Exception {
        CountDownLatch matching = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        lenient().when(bookRepository.findAllWithMetadata()).thenAnswer(_ -> {
            matching.countDown();
            assertThat(goOn.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of(book(1, "Dune"));
        });
        store.write("Dune.epub.po", "1".getBytes(UTF_8));
        service.linkNewBooksInBackground(settings);
        assertThat(matching.await(10, TimeUnit.SECONDS)).isTrue();

        service.linkNewBooksInBackground(new MoonSyncSettings());
        goOn.countDown();
        overviewWhenLinked();

        verify(matchRepository, never()).saveAndFlush(any());
    }

    @Test
    void theOverviewSaysWhyLinkingInTheBackgroundFailed() {
        google.failure = Problem.UNREACHABLE;

        service.linkNewBooksInBackground(settings);

        assertThat(overviewWhenLinked().problem()).isEqualTo(Problem.UNREACHABLE);
    }

    /** Else it would be linked to the name without the number, and the phone's copy count as another volume from then on. */
    @Test
    void aBookToStartThatThePhoneHasUnderAnotherNameWaitsWhileItsFileIsLocked() {
        BookEntity dune = book(1, "Dune");
        BookFileEntity bookFile = dune.getBookFiles().iterator().next();
        lenient().when(bookRepository.findAllWithMetadata()).thenReturn(List.of(dune));
        lenient().when(bookFileRepository.findAndLockWithoutWaiting(1L)).thenThrow(new CannotAcquireLockException("locked")).thenReturn(Optional.of(bookFile));
        store.write("Dune_230.epub.po", "1".getBytes(UTF_8));

        service.link(MoonLinkedFile.notLinkedYet(USER, bookFile, "Dune.epub", true), settings, false);

        verify(matchRepository, never()).saveAndFlush(any());
    }

    private MoonLinkOverview overviewWhenLinked() {
        return await().atMost(10, TimeUnit.SECONDS).until(() -> service.overview(settings), overview -> !overview.linking());
    }

    private static BookEntity book(long id, String title) {
        BookEntity book = BookEntity.builder().id(id).metadata(BookMetadataEntity.builder().title(title).build())
                .libraryPath(LibraryPathEntity.builder().path("/nowhere").build()).build();
        book.setBookFiles(Set.of(BookFileEntity.builder().id(id).book(book).fileName(title + ".epub").fileSubPath("")
                .isBookFormat(true).bookType(BookFileType.EPUB).build()));
        return book;
    }
}
