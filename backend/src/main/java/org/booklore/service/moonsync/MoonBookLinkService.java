package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookRepository;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.book.BookAccessService;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.moonsync.matching.BookIdentity;
import org.booklore.service.moonsync.matching.GrimmoryBookFile;
import org.booklore.service.moonsync.matching.MoonBookFile;
import org.booklore.service.moonsync.matching.MoonBookMatcher;
import org.booklore.service.moonsync.matching.MoonMatch;
import org.booklore.service.moonsync.matching.MoonMatches;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Which of Moon+'s books is which book file, for the linked user. Nothing is linked while Moon+ sync is off. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonBookLinkService {

    /** The formats both Moon+ and Grimmory read and that have positions to sync. */
    private static final Set<BookFileType> SYNCABLE = EnumSet.of(BookFileType.EPUB, BookFileType.MOBI, BookFileType.AZW3, BookFileType.PDF);
    /** As long as the column. File systems on phones allow 255. */
    private static final int LONGEST_NAME = 500;

    private final MoonFolderListing folderListing;
    private final MoonBookMatchRepository matchRepository;
    private final BookRepository bookRepository;
    private final UserRepository userRepository;
    private final BookLoreUserTransformer userTransformer;
    private final BookAccessService bookAccessService;
    private final TransactionTemplate transactionTemplate;

    private final ReentrantLock linking = new ReentrantLock();
    /** Why the last run left Moon+'s books without a match, by name. Only ever shown, so a restart may lose it. */
    private volatile Map<String, MoonMatches.Reason> unmatched = Map.of();

    /** Whether Moon+ sync is on and has what it needs. */
    public static boolean isActive(MoonSyncSettings settings) {
        MoonSyncSettings.Connection connection = settings.getConnection();
        return connection.isEnabled() && connection.getLinkedUserId() != null
                && connection.getDriveFolderId() != null && !connection.getDriveFolderId().isBlank();
    }

    static MoonConnection connection(MoonSyncSettings.Connection settings) {
        return new MoonConnection(settings.getDriveFolderId(), settings.getServiceAccountFile());
    }

    /**
     * Looks through Moon+'s folder for books that aren't linked yet and links those it recognizes. Links there are stay,
     * except those of deleted books.
     *
     * @throws MoonStoreException when Moon+'s folder can't be read
     */
    public void linkNewBooks(MoonSyncSettings settings) {
        if (!isActive(settings)) {
            return;
        }
        linking.lock();
        try {
            // Those of another folder or user, if this run fails.
            unmatched = Map.of();
            List<MoonBookFile> moonBooks = MoonBookFile.of(folderListing.refresh(connection(settings.getConnection()))).stream()
                    .filter(book -> book.name().length() <= LONGEST_NAME)
                    .toList();
            long userId = settings.getConnection().getLinkedUserId();
            MoonMatches matches = transactionTemplate.execute(_ -> match(userId, moonBooks));
            unmatched = Map.copyOf(matches.unmatched());
            log.info("Moon+ sync: {} books in the folder, {} newly linked, {} without a match",
                    moonBooks.size(), matches.found().size(), matches.unmatched().size());
        } finally {
            linking.unlock();
        }
    }

    private MoonMatches match(long userId, List<MoonBookFile> moonBooks) {
        Optional<BookLoreUser> user = findUser(userId);
        if (user.isEmpty()) {
            log.warn("Moon+ sync: the linked user {} no longer exists", userId);
            return new MoonMatches(List.of(), Map.of());
        }
        matchRepository.deleteForDeletedBooks();
        Map<Long, MoonBookMatchEntity> known = matchRepository.findByUserIdOrderByMoonFileName(userId).stream()
                .collect(Collectors.toMap(match -> match.getBookFile().getId(), Function.identity()));
        Map<Long, BookFileEntity> bookFiles = new HashMap<>();
        List<GrimmoryBookFile> matchable = new ArrayList<>();
        for (BookEntity book : bookRepository.findAllWithMetadata()) {
            boolean accessible = bookAccessService.isAccessible(user.get(), book);
            for (BookFileEntity file : syncableFiles(book)) {
                bookFiles.put(file.getId(), file);
                matchable.add(toMatchable(file, accessible));
            }
        }

        MoonMatches matches = MoonBookMatcher.match(moonBooks, matchable,
                known.values().stream().map(MoonBookLinkService::toMatch).toList());
        Instant now = Instant.now();
        for (MoonMatch found : matches.found()) {
            // The same row for a book file that had another Moon+ file: a new one would break the unique key.
            MoonBookMatchEntity match = Optional.ofNullable(known.get(found.bookFileId())).orElseGet(MoonBookMatchEntity::new);
            match.setUserId(userId);
            match.setBookFile(bookFiles.get(found.bookFileId()));
            match.setMoonFileName(found.moonFileName());
            match.setStrategy(found.strategy());
            match.setConfidence(found.confidence());
            match.setMatchedAt(now);
            matchRepository.save(match);
            log.debug("Moon+ sync: linked '{}' to book file {} by {} ({})", found.moonFileName(), found.bookFileId(), found.strategy(), found.confidence());
        }
        matches.unmatched().forEach((name, reason) -> log.debug("Moon+ sync: '{}' stays without a match: {}", name, reason));
        return matches;
    }

    /** A replaced file can be another edition, or another book: positions in the old one mean nothing in it. */
    @EventListener
    @Transactional
    public void onBookFileReplaced(BookFileReplacedEvent event) {
        if (matchRepository.deleteByBookFileId(event.bookFileId()) > 0) {
            log.info("Moon+ sync: unlinked book file {}, whose content was replaced", event.bookFileId());
        }
    }

    /** Every link of the linked user, by title. */
    public MoonLinkOverview overview(MoonSyncSettings settings) {
        if (!isActive(settings)) {
            return MoonLinkOverview.EMPTY;
        }
        Folder folder = readFolder(settings);
        long userId = settings.getConnection().getLinkedUserId();
        return transactionTemplate.execute(_ -> {
            Optional<BookLoreUser> user = findUser(userId);
            List<MoonBookMatchEntity> matches = matchRepository.findByUserIdOrderByMoonFileName(userId);
            List<MoonBookLink> linked = matches.stream()
                    .filter(match -> !Boolean.TRUE.equals(match.getBookFile().getBook().getDeleted()))
                    .map(match -> toLink(match.getBookFile(), match, folder, canAccess(user, match.getBookFile().getBook())))
                    .sorted(Comparator.comparing(MoonBookLink::bookTitle, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            Set<String> linkedNames = linked.stream().map(MoonBookLink::moonFileName).collect(Collectors.toSet());
            List<UnlinkedMoonBook> unlinked = folder.books().stream()
                    .filter(name -> !linkedNames.contains(name))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .map(name -> new UnlinkedMoonBook(name, unmatched.get(name)))
                    .toList();
            return new MoonLinkOverview(linked, unlinked, folder.problem());
        });
    }

    /**
     * How each of the book's files stands with Moon+. Empty for a book Moon+ can't read, and for anyone but the linked
     * user and admins: whose phone is linked is nobody else's business.
     */
    public List<MoonBookLink> linksOf(long bookId, BookLoreUser requester, MoonSyncSettings settings) {
        if (!isActive(settings)) {
            return List.of();
        }
        long userId = settings.getConnection().getLinkedUserId();
        if (!requester.getPermissions().isAdmin() && !Objects.equals(requester.getId(), userId)) {
            return List.of();
        }
        Folder folder = readFolder(settings);
        return transactionTemplate.execute(_ -> bookRepository.findByIdWithMetadata(bookId).map(book -> {
            boolean accessible = canAccess(findUser(userId), book);
            Map<Long, MoonBookMatchEntity> matches = matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                    .collect(Collectors.toMap(match -> match.getBookFile().getId(), Function.identity()));
            return syncableFiles(book).stream()
                    .sorted(Comparator.comparing(BookFileEntity::getId))
                    .map(file -> toLink(file, matches.get(file.getId()), folder, accessible))
                    .toList();
        }).orElse(List.of()));
    }

    /** @param problem why it couldn't be read, or null */
    private record Folder(Set<String> books, MoonStoreException.Problem problem) {
    }

    private Folder readFolder(MoonSyncSettings settings) {
        try {
            return new Folder(MoonBookFile.of(folderListing.recent(connection(settings.getConnection()))).stream()
                    .map(MoonBookFile::name).collect(Collectors.toSet()), null);
        } catch (MoonStoreException e) {
            log.debug("Moon+ sync: can't read the folder", e);
            return new Folder(Set.of(), e.getProblem());
        }
    }

    private Optional<BookLoreUser> findUser(long userId) {
        return userRepository.findByIdWithDetails(userId).map(userTransformer::toDTO);
    }

    private boolean canAccess(Optional<BookLoreUser> user, BookEntity book) {
        return user.isPresent() && bookAccessService.isAccessible(user.get(), book);
    }

    private static MoonBookLink toLink(BookFileEntity file, MoonBookMatchEntity match, Folder folder, boolean accessible) {
        String title = title(file.getBook()).orElse(file.getFileName());
        MoonLinkState state;
        if (!accessible) {
            state = MoonLinkState.NO_ACCESS;
        } else if (match == null) {
            state = MoonLinkState.NOT_LINKED;
        } else if (folder.problem() != null) {
            state = MoonLinkState.FOLDER_UNAVAILABLE;
        } else {
            state = folder.books().contains(match.getMoonFileName()) ? MoonLinkState.LINKED : MoonLinkState.MOON_FILE_MISSING;
        }
        if (match == null) {
            return new MoonBookLink(file.getBook().getId(), title, file.getId(), file.getFileName(), state, null, null, null, null);
        }
        return new MoonBookLink(file.getBook().getId(), title, file.getId(), file.getFileName(), state,
                match.getMoonFileName(), match.getStrategy(), match.getConfidence(), match.getMatchedAt());
    }

    private static List<BookFileEntity> syncableFiles(BookEntity book) {
        Collection<BookFileEntity> files = book.getBookFiles();
        return files == null ? List.of() : files.stream()
                .filter(file -> file.isBookFormat() && SYNCABLE.contains(file.getBookType()))
                .toList();
    }

    private static GrimmoryBookFile toMatchable(BookFileEntity file, boolean accessible) {
        BookEntity book = file.getBook();
        BookMetadataEntity metadata = book.getMetadata();
        String author = null;
        String isbn = null;
        if (metadata != null) {
            isbn = metadata.getIsbn13() != null ? metadata.getIsbn13() : metadata.getIsbn10();
            if (metadata.getAuthors() != null) {
                author = metadata.getAuthors().stream().map(AuthorEntity::getName).collect(Collectors.joining(", "));
            }
        }
        BookFileEntity primary = book.getPrimaryBookFile();
        return new GrimmoryBookFile(file.getId(), book.getId(), primary != null && file.getId().equals(primary.getId()), accessible,
                new BookIdentity(file.getFileName(), title(book).orElse(null), author, isbn));
    }

    private static MoonMatch toMatch(MoonBookMatchEntity match) {
        return new MoonMatch(match.getMoonFileName(), match.getBookFile().getId(), match.getStrategy(), match.getConfidence());
    }

    private static Optional<String> title(BookEntity book) {
        return Optional.ofNullable(book.getMetadata()).map(BookMetadataEntity::getTitle).filter(title -> !title.isBlank());
    }
}
