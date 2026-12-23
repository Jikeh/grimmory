package org.booklore.service.moonsync;

import org.booklore.mapper.MoonBookLinkMapper;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.BookRepository;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.book.BookAccessService;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;

/** What can't be shown against the database: things that happen while books are being linked. */
@ExtendWith(MockitoExtension.class)
class MoonBookLinkServiceTest {

    private static final long USER = 7;

    @Mock private MoonBookMatchRepository matchRepository;
    @Mock private BookRepository bookRepository;
    @Mock private BookFileRepository bookFileRepository;
    @Mock private UserRepository userRepository;
    @Mock private BookLoreUserTransformer userTransformer;
    @Mock private BookAccessService bookAccessService;
    @Mock private MoonBookLinkMapper linkMapper;
    @Mock private PlatformTransactionManager transactionManager;

    private final InMemoryMoonStore store = new InMemoryMoonStore(Clock.systemUTC());
    private final SlowGoogle google = new SlowGoogle();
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
        lenient().when(matchRepository.findByUserIdAndBookFileId(anyLong(), anyLong())).thenReturn(Optional.empty());
        lenient().when(bookFileRepository.getReferenceById(anyLong()))
                .thenAnswer(call -> BookFileEntity.builder().id(call.getArgument(0)).build());
        service = new MoonBookLinkService(new MoonFolderListing(google), matchRepository, bookRepository, bookFileRepository,
                userRepository, userTransformer, bookAccessService, new TransactionTemplate(transactionManager), linkMapper);
    }

    @Test
    void aBookFileDeletedWhileLinkingCostsOnlyItsOwnLink() {
        BookEntity dune = book(1, "Dune");
        BookEntity emma = book(2, "Emma");
        lenient().when(bookRepository.findAllWithMetadata()).thenReturn(List.of(dune, emma));
        store.write("Dune.epub.po", "1".getBytes(UTF_8));
        store.write("Emma.epub.po", "1".getBytes(UTF_8));
        List<Long> stored = new ArrayList<>();
        lenient().when(matchRepository.saveAndFlush(any())).thenAnswer(call -> {
            MoonBookMatchEntity match = call.getArgument(0);
            if (match.getBookFile().getId() == 1) {
                throw new DataIntegrityViolationException("no such book file");
            }
            stored.add(match.getBookFile().getId());
            return match;
        });

        service.linkNewBooks(settings);

        assertThat(stored).containsExactly(2L);
    }

    @Test
    void linkingInTheBackgroundKeepsNobodyWaitingButTheOverview() throws Exception {
        google.answers = new CountDownLatch(1);

        service.linkNewBooksInBackground(settings);
        CompletableFuture<?> overview = CompletableFuture.supplyAsync(() -> service.overview(settings));

        assertThat(google.asked.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(overview).isNotDone();
        google.answers.countDown();
        assertThat(overview).succeedsWithin(10, TimeUnit.SECONDS);
    }

    @Test
    void theOverviewSaysWhyLinkingInTheBackgroundFailed() {
        google.failure = Problem.UNREACHABLE;

        service.linkNewBooksInBackground(settings);

        assertThat(service.overview(settings).problem()).isEqualTo(Problem.UNREACHABLE);
    }

    private static BookEntity book(long id, String title) {
        BookEntity book = BookEntity.builder().id(id).metadata(BookMetadataEntity.builder().title(title).build()).build();
        book.setBookFiles(Set.of(BookFileEntity.builder().id(id).book(book).fileName(title + ".epub").fileSubPath("")
                .isBookFormat(true).bookType(BookFileType.EPUB).build()));
        return book;
    }

    /** Google, which answers when it is told to. */
    private final class SlowGoogle implements MoonStoreFactory {

        private final CountDownLatch asked = new CountDownLatch(1);
        private CountDownLatch answers = new CountDownLatch(0);
        private Problem failure;

        @Override
        public MoonStore open(MoonConnection connection) {
            asked.countDown();
            try {
                answers.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (failure != null) {
                throw new MoonStoreException(failure, "The test asked for " + failure);
            }
            return store;
        }

        @Override
        public String account(MoonConnection connection) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FolderInfo inspect(MoonConnection connection) {
            throw new UnsupportedOperationException();
        }
    }
}
