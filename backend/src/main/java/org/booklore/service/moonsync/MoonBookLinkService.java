package org.booklore.service.moonsync;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.mapper.MoonBookLinkMapper;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonNameMatch;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.BookRepository;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.repository.MoonPdfHighlightRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.book.BookAccessService;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.file.BookFileContentTracker;
import org.booklore.service.moonsync.matching.GrimmoryBookFile;
import org.booklore.service.moonsync.matching.MoonBookFile;
import org.booklore.service.moonsync.matching.MoonBookMatcher;
import org.booklore.service.moonsync.matching.MoonDownload;
import org.booklore.service.moonsync.matching.MoonDownloadName;
import org.booklore.service.moonsync.matching.MoonMatch;
import org.booklore.service.moonsync.matching.MoonMatches;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonFolderListing;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Which of Moon+'s books is which book file, for the linked user. Nothing is linked while Moon+ sync is off. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonBookLinkService {

    /** The formats both Moon+ and Grimmory read and that have positions to sync. */
    static final Set<BookFileType> SYNCABLE = EnumSet.of(BookFileType.EPUB, BookFileType.MOBI, BookFileType.AZW3, BookFileType.PDF);
    /** Those of them that have highlights at places in their text, unlike a PDF. */
    private static final Set<BookFileType> EBOOKS = EnumSet.of(BookFileType.EPUB, BookFileType.MOBI, BookFileType.AZW3);
    /** As long as the columns, of which the one for files that Grimmory made has room for the extension. File systems on phones allow 255. */
    private static final int LONGEST_NAME = 500;
    /** Enough for the requests that opening one book makes, and less than it takes to get from the phone to Grimmory. */
    private static final Duration JUST_NOW = Duration.ofSeconds(5);

    private final MoonFolderListing folderListing;
    private final MoonBookMatchRepository matchRepository;
    private final BookRepository bookRepository;
    private final BookFileRepository bookFileRepository;
    private final UserRepository userRepository;
    private final BookLoreUserTransformer userTransformer;
    private final BookAccessService bookAccessService;
    private final TransactionTemplate transactionTemplate;
    private final MoonBookLinkMapper linkMapper;
    private final MoonSyncStateRepository stateRepository;
    private final MoonHighlightRepository highlightRepository;
    private final MoonPdfHighlightRepository pdfHighlightRepository;
    private final DeletedHighlights deletedHighlights;
    private final MoonSyncHistory history;
    private final MoonWarningService warnings;
    private final MoonDownloads downloads;
    private final MoonMadeFiles madeFiles;
    private final MoonNews news;
    private final AnnotationService annotationService;
    private final MoonPdfHighlightService pdfHighlightService;

    private final ReentrantLock linking = new ReentrantLock();
    private final ExecutorService inOrder = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("moon-link").factory());
    private final AtomicInteger runs = new AtomicInteger();
    private volatile CompletableFuture<Void> lastRun = CompletableFuture.completedFuture(null);
    /** Why the last run left Moon+'s books without a match, by name. Only ever shown, so a restart may lose it. */
    private volatile Map<String, MoonMatches.Reason> unmatched = Map.of();
    /**
     * What looks for a book's files came to nothing, as when two books have the name: opening it again needn't go through the whole library
     * again. Only for a while, as a change to another book can settle it.
     */
    private final Cache<LookedFor, Boolean> inVain = Caffeine.newBuilder().maximumSize(1000).expireAfterWrite(Duration.ofMinutes(10)).build();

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
     * except those of deleted books, those that ignored a number and turn out to be another volume, those to a file that Grimmory made
     * when Moon+ has the book under another name and hasn't just downloaded it, and those to an older copy on the phone when Moon+ has a file for the book's last download.
     *
     * @throws MoonStoreException when Moon+'s folder can't be read
     */
    public void linkNewBooks(MoonSyncSettings settings) {
        linkNewBooks(settings, () -> false, _ -> false);
    }

    /**
     * @param outdated whether the settings were changed since; what is left to do is dropped then
     * @param isSynced whether a book file, by its ID, was synced just now under the name that it is linked to
     * @return the IDs of the book files that are to be synced under that name first, and keep their link until then, see {@link #hasNews}
     */
    private Set<Long> linkNewBooks(MoonSyncSettings settings, BooleanSupplier outdated, LongPredicate isSynced) {
        if (!isActive(settings) || outdated.getAsBoolean()) {
            return Set.of();
        }
        linking.lock();
        try {
            // Those of another folder or user, if this run fails.
            unmatched = Map.of();
            long userId = settings.getConnection().getLinkedUserId();
            List<MoonBookFile> moonBooks = listMoonBooks(userId, settings, outdated);
            if (outdated.getAsBoolean()) {
                return Set.of();
            }
            MoonMatches matches = transactionTemplate.execute(_ -> match(userId, moonBooks));
            matches.undone().forEach(match -> unlink(userId, match));
            Map<String, MoonMatches.Reason> reasons = new HashMap<>(matches.unmatched());
            Set<Long> notLinked = new HashSet<>();
            Set<Long> toSyncFirst = new HashSet<>();
            for (MoonMatch found : matches.found()) {
                if (outdated.getAsBoolean()) {
                    return toSyncFirst;
                }
                if (!isSynced.test(found.bookFileId()) && hasNews(userId, found, settings)) {
                    reasons.put(found.moonFileName(), MoonMatches.Reason.OTHER_COPY);
                    notLinked.add(found.bookFileId());
                    toSyncFirst.add(found.bookFileId());
                    continue;
                }
                store(userId, found, file -> matches.unforeseen().contains(file.getId()) && settings.getProgress().isStartInMoon()
                        && MoonProgressService.isSent(file.getBookType(), settings)).ifPresent(reason -> {
                    reasons.put(found.moonFileName(), reason);
                    notLinked.add(found.bookFileId());
                });
            }
            unmatched = Map.copyOf(reasons);
            if (!matches.undone().isEmpty() || !matches.found().isEmpty()) {
                // Those of a link go with it.
                warnings.tell(userId);
            }
            log.info("Moon+ sync: {} books in the folder, {} newly linked, {} without a match",
                    moonBooks.size(), matches.found().size() + matches.unmatched().size() - reasons.size(), reasons.size());
            matches.otherCopies().forEach((name, bookFileId) -> {
                if (notLinked.contains(bookFileId)) {
                    return;
                }
                try {
                    history.addOtherCopy(userId, bookFileId, name);
                } catch (RuntimeException e) {
                    // The books are linked by now, and the next run says it.
                    log.warn("Moon+ sync: can't record that '{}' is another copy: {}", name, e.toString());
                }
            });
            return toSyncFirst;
        } finally {
            linking.unlock();
        }
    }

    /**
     * Whether there is {@link MoonNews} of an older copy on the phone when the book is about to be linked to the download: nothing looks at the older copy after that. Not about any other match, which the phone has instead of the one before.
     */
    private boolean hasNews(long userId, MoonMatch found, MoonSyncSettings settings) {
        if (!downloads.isLast(userId, found.bookFileId(), found.moonFileName())) {
            return false;
        }
        Optional<MoonLinkedFile> before = transactionTemplate.execute(_ -> matchRepository.findByUserIdAndBookFileId(userId, found.bookFileId())
                .filter(match -> !match.getMoonFileName().equals(found.moonFileName())).map(MoonBookLinkService::toLinkedFile));
        return before != null && before.filter(link -> news.isThere(link, settings)).isPresent();
    }

    private List<MoonBookFile> listMoonBooks(long userId, MoonSyncSettings settings, BooleanSupplier outdated) {
        List<MoonFile> files;
        try {
            files = folderListing.refresh(connection(settings.getConnection()));
        } catch (MoonStoreException e) {
            if (!outdated.getAsBoolean()) {
                warnings.folderFailed(userId, e.getProblem());
            }
            throw e;
        }
        if (!outdated.getAsBoolean()) {
            warnings.settle(userId, MoonWarningKind.FOLDER_UNAVAILABLE, Optional.empty());
        }
        return moonBooks(userId, files);
    }

    private List<MoonBookFile> moonBooks(long userId, List<MoonFile> files) {
        return MoonBookFile.of(files, madeFiles.madeFor(userId)).stream().filter(book -> book.name().length() <= LONGEST_NAME).toList();
    }

    /**
     * Links the files of a book that aren't linked yet, or only to a file that Grimmory made and Moon+ never wrote to, or that Moon+ has downloaded under another name
     * since, if there is one by now that Moon+ made for them. Makes nothing itself. When Moon+'s folder can't be read, that is a warning, and nothing is linked.
     */
    void linkIfFound(long bookId, MoonSyncSettings settings) {
        linkIfFound(bookId, _ -> true, settings);
    }

    /**
     * {@link #linkIfFound(long, MoonSyncSettings)} for some files of a book only.
     *
     * @param which given each file that has anything to sync
     */
    void linkIfFound(long bookId, Predicate<BookFileEntity> which, MoonSyncSettings settings) {
        List<Unfound> unfound = findUnfound(bookId, which, settings);
        if (unfound.isEmpty()) {
            return;
        }
        long userId = settings.getConnection().getLinkedUserId();
        try {
            List<MoonFile> files = folderListing.notOlderThan(JUST_NOW, connection(settings.getConnection()));
            warnings.settle(userId, MoonWarningKind.FOLDER_UNAVAILABLE, Optional.empty());
            Set<String> ofMoon = moonBooks(userId, files).stream().filter(book -> !book.madeHere()).map(MoonBookFile::name).collect(Collectors.toSet());
            Map<Unfound, Set<String>> found = unfound.stream().collect(Collectors.toMap(Function.identity(), one -> one.findIn(ofMoon)));
            found.values().removeIf(Set::isEmpty);
            LookedFor look = new LookedFor(connection(settings.getConnection()), userId, found);
            if (found.isEmpty() || inVain.getIfPresent(look) != null) {
                return;
            }
            linking.lock();
            try {
                if (inVain.getIfPresent(look) != null || !findUnfound(bookId, which, settings).equals(unfound)) {
                    // The reader's two requests come at the same time, and the other one was first.
                    return;
                }
                // Looks at every book, as another one can have the better claim to the file.
                Set<Long> toSyncFirst = linkNewBooks(settings, () -> false, _ -> false);
                if (toSyncFirst.isEmpty() && !unmatched.containsValue(MoonMatches.Reason.BUSY) && findUnfound(bookId, which, settings).equals(unfound)) {
                    inVain.put(look, true);
                }
            } finally {
                linking.unlock();
            }
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't look for the files of book {} ({}): {}", bookId, e.getProblem(), e.getMessage());
            if (e.getProblem().affectsEveryBook()) {
                warnings.folderFailed(userId, e.getProblem());
            }
        }
    }

    /** @param linkedTo the name of the file that it is linked to, which Moon+ may not have; null when it isn't linked */
    private record Unfound(GrimmoryBookFile file, @Nullable String linkedTo) {

        /**
         * @param ofMoon the names of the books that Moon+ has files of its own of
         * @return those that can be this one, or only the one that Moon+ downloaded last, if that is there; none when it is linked to one of them already
         */
        Set<String> findIn(Set<String> ofMoon) {
            Set<String> downloaded = ofMoon.stream().filter(name -> MoonDownloadName.withoutRandomNumber(name).equals(file.downloadedAs())).collect(Collectors.toSet());
            if (!downloaded.isEmpty()) {
                return downloaded.contains(linkedTo) ? Set.of() : downloaded;
            }
            return ofMoon.contains(linkedTo) ? Set.of() : ofMoon.stream().filter(name -> MoonBookMatcher.canBe(name, file)).collect(Collectors.toSet());
        }
    }

    /** @param found by file, the names in Moon+'s folder that can be its own */
    private record LookedFor(MoonConnection connection, long userId, Map<Unfound, Set<String>> found) {
    }

    /** Of a book's files that have anything to sync, those that no file of Moon+'s own is known for, or that Moon+ has downloaded under another name since. */
    private List<Unfound> findUnfound(long bookId, Predicate<BookFileEntity> which, MoonSyncSettings settings) {
        return fromOpenBook(bookId, settings, (userId, book) -> {
            Map<Long, MoonBookMatchEntity> links = matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                    .collect(Collectors.toMap(match -> match.getBookFile().getId(), Function.identity()));
            // In the same order each time: they are compared with those of the next time.
            return syncableFiles(book).stream().sorted(Comparator.comparing(BookFileEntity::getId)).filter(file -> isSynced(file, settings)).filter(which)
                    .filter(file -> !links.containsKey(file.getId()) || mayBeWithoutFile(links.get(file.getId())) || isDownloadedSince(links.get(file.getId())))
                    .map(file -> new Unfound(toMatchable(file, true, downloads.of(userId, file.getId())),
                            Optional.ofNullable(links.get(file.getId())).map(MoonBookMatchEntity::getMoonFileName).orElse(null)))
                    .toList();
        });
    }

    /** Whether Moon+ is known to have downloaded a linked file, and calls it something else than the link does. */
    private boolean isDownloadedSince(MoonBookMatchEntity link) {
        long bookFileId = link.getBookFile().getId();
        return downloads.of(link.getUserId(), bookFileId).isPresent() && !downloads.isLast(link.getUserId(), bookFileId, link.getMoonFileName());
    }

    /** Whether a link may be to no file of Moon+'s own: Grimmory made it, or was to and couldn't, as without a spare file. */
    private boolean mayBeWithoutFile(MoonBookMatchEntity link) {
        return madeFiles.isUnread(link.getUserId(), link.getMoonFileName()) || !stateRepository.existsById(link.getId());
    }

    /** @return nothing while sync is off, for a deleted book, or for one the linked user can't open */
    private <T> List<T> fromOpenBook(long bookId, MoonSyncSettings settings, BiFunction<Long, BookEntity, List<T>> files) {
        if (!isActive(settings)) {
            return List.of();
        }
        long userId = settings.getConnection().getLinkedUserId();
        return transactionTemplate.execute(_ -> bookRepository.findByIdWithMetadata(bookId)
                .filter(book -> canAccess(findUser(userId), book))
                .map(book -> files.apply(userId, book))
                .orElse(List.of()));
    }

    /**
     * Links a file that someone reads or highlights in Grimmory: to Moon+'s file of the book if there is one by now, and else to the name that it
     * will have, for whoever makes it. By the rules of any link, so not when files of several books have that name.
     *
     * @param file     one of {@link #filesToStart}, or a linked one by its {@link #otherNames other name}
     * @param isSynced whether it was synced just now under the name that it is linked to, if any
     * @throws MoonStoreException when Moon+'s folder can't be read
     */
    Linking link(MoonLinkedFile file, MoonSyncSettings settings, boolean isSynced) {
        linking.lock();
        try {
            if (linkNewBooks(settings, () -> false, bookFileId -> isSynced && bookFileId == file.bookFileId()).contains(file.bookFileId())) {
                return Linking.TO_SYNC_FIRST;
            }
            String name = file.moonFileName();
            if (isLinkedTo(file, name)) {
                return Linking.LINKED;
            }
            if (unmatched.containsValue(MoonMatches.Reason.BUSY)) {
                // It can be one of those, by a name with a number. The next page read or highlight tries again.
                return Linking.BUSY;
            }
            List<MoonBookFile> moonBooks = moonBooks(file.userId(), folderListing.recent(connection(settings.getConnection())));
            Optional<MoonNameMatch> by = canGetName(file, moonBooks) ? claimName(file, name, settings) : Optional.empty();
            if (by.isEmpty()) {
                return Linking.REFUSED;
            }
            return store(file.userId(), new MoonMatch(name, file.bookFileId(), by.get()), _ -> true).isEmpty() ? Linking.LINKED : Linking.BUSY;
        } finally {
            linking.unlock();
        }
    }

    /** What came of {@link #link}. */
    enum Linking {
        LINKED,
        /** Under the name that it is linked to, so that nothing is lost. The link stays as it is until then. */
        TO_SYNC_FIRST,
        /** Something else is changing a book, so trying again soon can help. */
        BUSY,
        /** The name isn't its own, or Moon+ has the book under another one. */
        REFUSED
    }

    /**
     * Whether a linked book is to get another name before a file is made for it: the phone doesn't have it under the one that it is linked to, as far as that can be
     * told. Not once Moon+ has written under that.
     */
    boolean isToBeLinkedAnew(MoonLinkedFile link, MoonSyncSettings settings) {
        return otherNames(link.bookId(), file -> file.getId() == link.bookFileId(), settings).stream()
                .anyMatch(other -> !isLinkedToMoonsOwn(other.link(), lastSeen(link.userId(), settings)));
    }

    /**
     * Makes another name free for a linked book, if it can have that by the rules of any link: not when another book has the better claim to it. One that had it until
     * Moon+ downloaded this one loses its link.
     *
     * @return how the name would be the book file's; empty when it can't
     */
    Optional<MoonNameMatch> claimName(MoonLinkedFile link, String name, MoonSyncSettings settings) {
        if (name.length() > LONGEST_NAME) {
            return Optional.empty();
        }
        Stream<MoonBookFile> others = moonBooks(link.userId(), folderListing.refresh(connection(settings.getConnection()))).stream().filter(book -> !book.name().equals(name));
        List<MoonBookFile> withThisOne = Stream.concat(others, Stream.of(new MoonBookFile(name, null, null, null))).toList();
        MoonMatches matches = transactionTemplate.execute(_ -> match(link.userId(), withThisOne));
        Optional<MoonNameMatch> by = matches.found().stream()
                .filter(found -> found.bookFileId() == link.bookFileId() && found.moonFileName().equals(name)).map(MoonMatch::by).findFirst();
        by.ifPresent(_ -> matches.undone().stream().filter(undone -> undone.moonFileName().equals(name)).forEach(undone -> unlink(link.userId(), undone)));
        return by;
    }

    /**
     * Linked to the same files of Moon+'s, which have another name now, so all that is known of them still holds. But the phone's copy of that name hasn't seen any
     * highlight yet.
     *
     * @param position null when it has none, or that couldn't be renamed
     * @param notes    the same of the highlight file
     * @return false when something else changes the book file, and it is still linked to the old name
     */
    boolean rename(MoonLinkedFile link, String name, MoonNameMatch by, @Nullable RenamedPosition position, @Nullable RenamedNotes notes) {
        AtomicBoolean isRenamed = new AtomicBoolean();
        change(new MoonMatch(name, link.bookFileId(), by), bookFile -> matchRepository.findByUserIdAndBookFileId(link.userId(), link.bookFileId())
                .filter(match -> match.getMoonFileName().equals(link.moonFileName())).ifPresent(match -> {
                    match.setMoonFileName(name);
                    match.setMatchedBy(by);
                    match.setPlaceUnknown(match.isPlaceUnknown() || position == null);
                    // By the copy that the phone had until now.
                    match.setPhoneSize(null);
                    match.setPhoneSizeAt(null);
                    pdfHighlightRepository.setAllUnconfirmed(match.getId());
                    if (notes == null) {
                        match.forgetHighlightFile();
                        forgetHighlightsOf(match);
                    } else {
                        match.setHighlightsSentHash(null);
                        boolean isSeen = notes.md5Before() == null || notes.md5Before().equals(match.getHighlightsMd5());
                        match.setHighlightsMd5(isSeen ? notes.file().md5() : null);
                        match.setHighlightsWrittenMd5(notes.file().md5());
                        highlightRepository.setAllUnseen(match.getId());
                    }
                    if (position != null) {
                        stateRepository.findById(match.getId()).ifPresent(state -> {
                            state.setMoonMd5(position.file().md5());
                            state.setMoonModifiedAt(position.file().modifiedAt().truncatedTo(ChronoUnit.MILLIS));
                        });
                    }
                    matchRepository.saveAndFlush(match);
                    madeFiles.linked(link.userId(), name, link.bookFileId());
                    isRenamed.set(true);
                }));
        return isRenamed.get();
    }

    /** @param file as it is under its new name */
    record RenamedPosition(MoonFile file) {
    }

    /**
     * @param md5Before of the file under its old name; null when that was renamed before, or there was none and another book's of the new name was emptied
     * @param file      as it is under its new name
     */
    record RenamedNotes(@Nullable String md5Before, MoonFile file) {
    }

    /** Not once Moon+ has written under the one that it is linked to, nor when another file in the folder has it. */
    private boolean canGetName(MoonLinkedFile file, List<MoonBookFile> moonBooks) {
        String name = file.moonFileName();
        return !isLinkedToMoonsOwn(file, moonBooks) && name.length() <= LONGEST_NAME && moonBooks.stream().noneMatch(book -> book.name().equals(name));
    }

    /** By the last look at the folder; none when it couldn't be read. */
    private List<MoonBookFile> lastSeen(long userId, MoonSyncSettings settings) {
        try {
            return moonBooks(userId, folderListing.recent(connection(settings.getConnection())));
        } catch (MoonStoreException e) {
            log.debug("Moon+ sync: can't tell yet what is in Moon+'s folder ({})", e.getProblem());
            return List.of();
        }
    }

    /** Whether Moon+ has written to a file of the name that a book is linked to: the phone has the book under that one then. */
    private boolean isLinkedToMoonsOwn(MoonLinkedFile file, List<MoonBookFile> moonBooks) {
        String linkedTo = linkedTo(file);
        return moonBooks.stream().anyMatch(book -> !book.madeHere() && book.name().equals(linkedTo));
    }

    private @Nullable String linkedTo(MoonLinkedFile file) {
        return matchRepository.findByUserIdAndBookFileId(file.userId(), file.bookFileId()).map(MoonBookMatchEntity::getMoonFileName).orElse(null);
    }

    /**
     * {@link #linkNewBooks} without waiting for it: Google may be slow, or not answer at all. What goes wrong is logged,
     * and {@link #overview} says it. A run for earlier settings ends, also when these turn sync off.
     */
    public synchronized void linkNewBooksInBackground(MoonSyncSettings settings) {
        int run = runs.incrementAndGet();
        lastRun = CompletableFuture.runAsync(() -> {
            try {
                linkNewBooks(settings, () -> runs.get() != run, _ -> false);
            } catch (MoonStoreException e) {
                log.warn("Moon+ sync: can't read the folder to link its books ({}): {}", e.getProblem(), e.getMessage());
            } catch (RuntimeException e) {
                log.error("Moon+ sync: linking books failed", e);
            }
        }, inOrder);
    }

    private MoonMatches match(long userId, List<MoonBookFile> moonBooks) {
        Optional<BookLoreUser> user = findUser(userId);
        if (user.isEmpty()) {
            log.warn("Moon+ sync: the linked user {} no longer exists", userId);
            return new MoonMatches(List.of(), Map.of(), Map.of(), Set.of(), List.of());
        }
        Map<Boolean, List<MoonBookMatchEntity>> byDeleted = matchRepository.findByUserIdOrderByMoonFileName(userId).stream()
                .collect(Collectors.partitioningBy(match -> Boolean.TRUE.equals(match.getBookFile().getBook().getDeleted())));
        List<MoonMatch> known = byDeleted.get(false).stream().map(MoonBookLinkService::toMatch).toList();
        Map<Long, MoonDownload> downloaded = downloads.ofUser(userId);
        List<GrimmoryBookFile> matchable = new ArrayList<>();
        for (BookEntity book : bookRepository.findAllWithMetadata()) {
            boolean accessible = bookAccessService.isAccessible(user.get(), book);
            syncableFiles(book).forEach(file -> matchable.add(toMatchable(file, accessible, Optional.ofNullable(downloaded.get(file.getId())))));
        }
        // Not to be linked, but volume 2 isn't a copy of volume 1 because its file is missing just now.
        bookFileRepository.findAllOfDeletedBooks().stream().filter(file -> SYNCABLE.contains(file.getBookType()))
                .forEach(file -> matchable.add(new GrimmoryBookFile(file.getId(), file.getBook().getId(), false, false, file.getFileName(), Set.of(), null)));

        MoonMatches matches = MoonBookMatcher.match(moonBooks, matchable, known);
        matches.unmatched().forEach((name, reason) -> log.debug("Moon+ sync: '{}' stays without a match: {}", name, reason));
        Stream<MoonMatch> ofDeletedBooks = byDeleted.get(true).stream().map(MoonBookLinkService::toMatch);
        return new MoonMatches(matches.found(), matches.unmatched(), matches.otherCopies(), matches.unforeseen(),
                Stream.concat(ofDeletedBooks, matches.undone().stream()).toList());
    }

    /** If it fails, the old link stays, and the next run tries again. */
    private void unlink(long userId, MoonMatch undone) {
        Optional<MoonMatches.Reason> failure = change(undone, _ ->
                matchRepository.findByUserIdAndBookFileId(userId, undone.bookFileId()).ifPresent(matchRepository::delete));
        if (failure.isEmpty()) {
            log.info("Moon+ sync: unlinked '{}' from book file {}", undone.moonFileName(), undone.bookFileId());
        }
    }

    /**
     * @param placeUnknown whether the phone can open the book before Grimmory's place is there, or has: Moon+'s folder has no file of that name
     *                     yet, or Grimmory couldn't have made it. More is known of a link that is there
     * @return why it couldn't be stored
     */
    private Optional<MoonMatches.Reason> store(long userId, MoonMatch found, Predicate<BookFileEntity> placeUnknown) {
        Optional<MoonMatches.Reason> failure = change(found, bookFile -> {
            // The same row for a book file that had another Moon+ file: a new one would break the unique key.
            MoonBookMatchEntity match = matchRepository.findByUserIdAndBookFileId(userId, found.bookFileId()).orElseGet(MoonBookMatchEntity::new);
            match.setPlaceUnknown(placeUnknown.test(bookFile) || match.isPlaceUnknown() || match.getId() != null && madeFiles.isUnread(userId, match.getMoonFileName()));
            if (match.getId() != null && !match.getMoonFileName().equals(found.moonFileName()) && downloads.isLast(userId, found.bookFileId(), found.moonFileName())) {
                downloads.rememberOlderCopy(userId, found.bookFileId(), match.getMoonFileName(), !madeFiles.isUnread(userId, match.getMoonFileName()));
            }
            if (match.getId() != null) {
                // All are about the other file.
                stateRepository.deleteById(match.getId());
                forgetHighlightsOf(match);
                if (downloads.isLast(userId, found.bookFileId(), found.moonFileName())) {
                    // What the download was given is known. Moon+ can go on with a deleted one in its file, which would come back otherwise.
                    pdfHighlightRepository.setAllUnconfirmed(match.getId());
                } else {
                    pdfHighlightRepository.deleteOfMatch(match.getId());
                }
                warnings.forget(match.getId());
            }
            match.setUserId(userId);
            match.setBookFile(bookFile);
            match.setMoonFileName(found.moonFileName());
            match.setMatchedBy(found.by());
            match.setMatchedAt(Instant.now());
            match.setOpenedPosition(null);
            match.setOpenedPercent(null);
            match.setOpenedUnsent(false);
            match.forgetHighlightFile();
            match.setPhoneSize(null);
            match.setPhoneSizeAt(null);
            match.setContentHash(BookFileContentTracker.hashOnDisk(bookFile).orElse(null));
            matchRepository.saveAndFlush(match);
            madeFiles.linked(userId, found.moonFileName(), found.bookFileId());
        });
        if (failure.isEmpty()) {
            log.debug("Moon+ sync: linked '{}' to book file {}", found.moonFileName(), found.bookFileId());
        }
        return failure;
    }

    /** What is known of single highlights in the file that a book was linked to. */
    private void forgetHighlightsOf(MoonBookMatchEntity match) {
        highlightRepository.deleteOfMatch(match.getId());
        deletedHighlights.detachFromMatch(match.getId());
    }

    /**
     * Each link in a transaction of its own, so that a book file someone else is changing or has deleted only costs its
     * own link. Doesn't wait for it: merging authors or scanning a library keeps files locked until all are done.
     *
     * @param change given the book file, locked
     * @return why it couldn't be done
     */
    private Optional<MoonMatches.Reason> change(MoonMatch match, Consumer<BookFileEntity> change) {
        try {
            boolean exists = Boolean.TRUE.equals(transactionTemplate.execute(_ -> {
                Optional<BookFileEntity> bookFile = bookFileRepository.findAndLockWithoutWaiting(match.bookFileId());
                bookFile.ifPresent(change);
                return bookFile.isPresent();
            }));
            return exists ? Optional.empty() : Optional.of(MoonMatches.Reason.NO_CANDIDATE);
        } catch (ConcurrencyFailureException | DataIntegrityViolationException e) {
            log.warn("Moon+ sync: couldn't change the link of '{}' to book file {}, which is being changed", match.moonFileName(), match.bookFileId());
            log.debug("Moon+ sync: changing the link failed", e);
            return Optional.of(MoonMatches.Reason.BUSY);
        }
    }

    /**
     * A replaced file can be another edition, or another book: positions in the old one mean nothing in it. Done after
     * the transaction that noticed it, which can be the scan of a whole library and would keep the links locked; also when
     * that is rolled back, because the file was replaced all the same. A link
     * made since, or before anyone noticed, can be to the new content already: that one stays.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onBookFileReplaced(BookFileReplacedEvent event) {
        if (matchRepository.deleteForOtherContent(event.bookFileId(), event.contentHash()) > 0) {
            log.info("Moon+ sync: unlinked book file {}, whose content was replaced", event.bookFileId());
        }
    }

    /** Every link of the linked user, by title. Not while books are being linked in the background: it says that, then. */
    public MoonLinkOverview overview(MoonSyncSettings settings) {
        if (!isActive(settings)) {
            return MoonLinkOverview.EMPTY;
        }
        if (!lastRun.isDone()) {
            return MoonLinkOverview.LINKING;
        }
        Folder folder = readFolder(settings);
        Integer spareFiles = folder.problem() == null && usesSpareFiles(settings) ? countSpareFiles(settings) : null;
        long userId = settings.getConnection().getLinkedUserId();
        return transactionTemplate.execute(_ -> {
            Optional<BookLoreUser> user = findUser(userId);
            List<MoonBookMatchEntity> matches = matchRepository.findByUserIdOrderByMoonFileName(userId);
            List<MoonBookLink> linked = matches.stream()
                    .filter(match -> !Boolean.TRUE.equals(match.getBookFile().getBook().getDeleted()))
                    .map(match -> toLink(match.getBookFile(), match, folder, canAccess(user, match.getBookFile().getBook()), settings, 0))
                    .sorted(Comparator.comparing(MoonBookLink::bookTitle, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            Set<String> linkedNames = linked.stream().map(MoonBookLink::moonFileName).collect(Collectors.toSet());
            List<UnlinkedMoonBook> unlinked = folder.books().stream()
                    .filter(name -> !linkedNames.contains(name))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .map(name -> new UnlinkedMoonBook(name, unmatched.get(name)))
                    .toList();
            return new MoonLinkOverview(linked, unlinked, folder.problem(), false, spareFiles);
        });
    }

    private static boolean usesSpareFiles(MoonSyncSettings settings) {
        return settings.getProgress().isStartInMoon() || MoonHighlightService.makesFiles(settings);
    }

    /** @return null when that can't be read just now */
    private Integer countSpareFiles(MoonSyncSettings settings) {
        try {
            return folderListing.spareFiles(connection(settings.getConnection()));
        } catch (MoonStoreException e) {
            log.debug("Moon+ sync: can't count the spare files", e);
            return null;
        }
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
        if (!concerns(requester, settings)) {
            return List.of();
        }
        Folder folder = readFolder(settings);
        return transactionTemplate.execute(_ -> bookRepository.findByIdWithMetadata(bookId).map(book -> {
            boolean accessible = canAccess(findUser(userId), book);
            Map<Long, MoonBookMatchEntity> matches = matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                    .collect(Collectors.toMap(match -> match.getBookFile().getId(), Function.identity()));
            return syncableFiles(book).stream()
                    .sorted(Comparator.comparing(BookFileEntity::getId))
                    .map(file -> {
                        MoonBookMatchEntity match = matches.get(file.getId());
                        long outdated = match == null || !accessible ? 0 : pdfHighlightService.countOutdatedOnPhone(toLinkedFile(match), settings);
                        return toLink(file, match, folder, accessible, settings, outdated);
                    })
                    .toList();
        }).orElse(List.of()));
    }

    /** Whether someone may see the linked user's sync and start it. */
    static boolean concerns(BookLoreUser requester, MoonSyncSettings settings) {
        return requester.getPermissions().isAdmin() || Objects.equals(requester.getId(), settings.getConnection().getLinkedUserId());
    }

    /** The book's files to sync for {@code requester}. */
    List<MoonLinkedFile> filesToSync(long bookId, BookLoreUser requester, MoonSyncSettings settings) {
        return isActive(settings) && concerns(requester, settings) ? filesToSync(bookId, settings) : List.of();
    }

    /** The book's files to sync, whoever asks. None in a deleted book, or in one the linked user can't open. */
    List<MoonLinkedFile> filesToSync(long bookId, MoonSyncSettings settings) {
        return fromOpenBook(bookId, settings, (userId, _) -> matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                .sorted(Comparator.comparing(match -> match.getBookFile().getId()))
                .map(MoonBookLinkService::toLinkedFile)
                .toList());
    }

    private static MoonLinkedFile toLinkedFile(MoonBookMatchEntity match) {
        BookFileEntity file = match.getBookFile();
        return new MoonLinkedFile(match.getId(), match.getUserId(), file.getBook().getId(), file.getId(), file.getBookType(), file.getFullFilePath(),
                match.getMoonFileName(), match.getMatchedAt(), holdsHighlights(file));
    }

    /**
     * Whether it is a file of its book whose highlights are synced. Grimmory has highlights by book, so two files mustn't share
     * them: it is the book's primary file, if that is an EPUB or a MOBI-family book, or else its first EPUB, or else its first MOBI-family book. Those of
     * PDFs are apart, so one PDF has them as well.
     */
    private static boolean holdsHighlights(BookFileEntity file) {
        return file.getBookType() == BookFileType.PDF ? holdsPdfHighlights(file) : holdsEbookHighlights(file);
    }

    /** The primary file, or else the first PDF. */
    private static boolean holdsPdfHighlights(BookFileEntity file) {
        BookFileEntity primary = file.getBook().getPrimaryBookFile();
        return syncableFiles(file.getBook()).stream().filter(each -> each.getBookType() == BookFileType.PDF)
                .min(Comparator.comparing((BookFileEntity pdf) -> primary == null || !pdf.getId().equals(primary.getId())).thenComparing(BookFileEntity::getId))
                .filter(pdf -> pdf.getId().equals(file.getId())).isPresent();
    }

    private static boolean holdsEbookHighlights(BookFileEntity file) {
        BookEntity book = file.getBook();
        BookFileEntity primary = book.getPrimaryBookFile();
        Optional<BookFileEntity> holder = isEbook(primary) ? Optional.of(primary) : syncableFiles(book).stream().filter(MoonBookLinkService::isEbook)
                .min(Comparator.comparing((BookFileEntity ebook) -> ebook.getBookType() != BookFileType.EPUB).thenComparing(BookFileEntity::getId));
        return holder.filter(ebook -> ebook.getId().equals(file.getId())).isPresent();
    }

    private static boolean isEbook(BookFileEntity file) {
        return file != null && file.isBookFormat() && EBOOKS.contains(file.getBookType());
    }

    /** Every linked file that can be synced now, by the rules of {@link #filesToSync}, and has anything that is. */
    List<SyncedFile> syncedFiles(MoonSyncSettings settings) {
        if (!isActive(settings)) {
            return List.of();
        }
        long userId = settings.getConnection().getLinkedUserId();
        return transactionTemplate.execute(_ -> {
            Optional<BookLoreUser> user = findUser(userId);
            return matchRepository.findByUserIdOrderByMoonFileName(userId).stream().map(MoonBookMatchEntity::getBookFile)
                    .filter(file -> isSynced(file, settings))
                    .filter(file -> !Boolean.TRUE.equals(file.getBook().getDeleted()) && canAccess(user, file.getBook()))
                    .map(file -> new SyncedFile(file.getBook().getId(), file.getId(), file.getBookType(), holdsHighlights(file))).toList();
        });
    }

    /** The books of {@link #syncedFiles}, each once. */
    List<Long> syncedBooks(MoonSyncSettings settings) {
        return syncedFiles(settings).stream().map(SyncedFile::bookId).distinct().toList();
    }

    /** @param holdsHighlights {@link MoonLinkedFile#holdsHighlights} */
    record SyncedFile(long bookId, long bookFileId, BookFileType type, boolean holdsHighlights) {
    }

    private static boolean isSynced(BookFileEntity file, MoonSyncSettings settings) {
        return MoonProgressService.isSynced(file.getBookType(), settings) || MoonHighlightService.isSynced(holdsHighlights(file), settings);
    }

    /** The book's files that aren't linked, but could be. None in a deleted book, or in one the linked user can't open. */
    List<MoonLinkedFile> filesToLink(long bookId, MoonSyncSettings settings) {
        return filesNotLinked(bookId, settings, file -> Optional.of(file.getFileName()));
    }

    /**
     * {@link #filesToLink}, by the name that the phone has to know each by: the one that Moon+ gave it when it downloaded it from Grimmory's catalog, or else its own, as
     * any other copy of it has. Without those that Moon+ gave a long name, as only its beginning is known.
     */
    List<MoonLinkedFile> filesToStart(long bookId, MoonSyncSettings settings) {
        return filesNotLinked(bookId, settings, file -> nameOnPhone(settings.getConnection().getLinkedUserId(), file));
    }

    private Optional<String> nameOnPhone(long userId, BookFileEntity file) {
        Optional<String> downloaded = downloads.of(userId, file.getId()).map(MoonDownload::moonFileName);
        return downloaded.isPresent() ? downloaded.filter(MoonDownloadName::isWhole) : Optional.of(file.getFileName());
    }

    /**
     * A linked file that the phone has under another name.
     *
     * @param name             that one
     * @param isDownload       whether Moon+ has downloaded it under that name. Otherwise nothing was ever made for the link, and the file here is called that by now
     * @param mayBeWithoutFile whether Moon+'s folder may have nothing for the link
     */
    record OtherName(MoonLinkedFile link, String name, boolean isDownload, boolean mayBeWithoutFile) {
    }

    /** Those of a book's linked files whose link, and what there is for it in Moon+'s folder, are to get another name. Only while anything may be written there. */
    List<OtherName> otherNames(long bookId, Predicate<BookFileEntity> which, MoonSyncSettings settings) {
        if (settings.getRunning().isDryRun()) {
            return List.of();
        }
        return fromOpenBook(bookId, settings, (userId, _) -> matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                .filter(match -> which.test(match.getBookFile()) && isSent(match.getBookFile(), settings))
                .sorted(Comparator.comparing(match -> match.getBookFile().getId()))
                .flatMap(match -> {
                    boolean isDownload = downloads.of(userId, match.getBookFile().getId()).isPresent();
                    boolean isOpen = isDownload || isStillToBeStarted(match) && !match.hasHadHighlightFile();
                    return nameOnPhone(userId, match.getBookFile()).filter(name -> isOpen && !name.equals(match.getMoonFileName()))
                            .map(name -> new OtherName(toLinkedFile(match), name, isDownload, mayBeWithoutFile(match))).stream();
                }).toList());
    }

    private static boolean isSent(BookFileEntity file, MoonSyncSettings settings) {
        return MoonProgressService.isSent(file.getBookType(), settings) || MoonHighlightService.isSent(holdsHighlights(file), file.getBookType(), settings);
    }

    /** Whether a file is linked to a name by now. */
    boolean isLinkedTo(MoonLinkedFile file, String name) {
        return name.equals(linkedTo(file));
    }

    /** Whether a file has highlights to start it in Moon+ with, and their file may be made. */
    boolean hasHighlightsToStartWith(MoonLinkedFile file, MoonSyncSettings settings) {
        return MoonHighlightService.mayMakeFile(file, settings) && !annotationService.getAnnotationsForBook(file.userId(), file.bookId()).isEmpty();
    }

    /** Whether it was linked to have its files made, and neither Grimmory nor Moon+ has written a position since. */
    private boolean isStillToBeStarted(MoonBookMatchEntity link) {
        return link.isPlaceUnknown() && !stateRepository.existsById(link.getId());
    }

    private List<MoonLinkedFile> filesNotLinked(long bookId, MoonSyncSettings settings, Function<BookFileEntity, Optional<String>> nameOnPhone) {
        return fromOpenBook(bookId, settings, (userId, book) -> {
            Set<Long> linked = matchRepository.findByUserIdAndBookFileBookId(userId, bookId).stream()
                    .map(match -> match.getBookFile().getId()).collect(Collectors.toSet());
            return syncableFiles(book).stream().filter(file -> !linked.contains(file.getId()))
                    .flatMap(file -> nameOnPhone.apply(file).map(name -> MoonLinkedFile.notLinkedYet(userId, file, name, holdsHighlights(file))).stream())
                    .toList();
        });
    }

    /** @param problem why it couldn't be read, or null */
    private record Folder(Set<String> books, MoonStoreException.Problem problem) {
    }

    private Folder readFolder(MoonSyncSettings settings) {
        try {
            return new Folder(MoonBookFile.of(folderListing.recent(connection(settings.getConnection())), _ -> null).stream()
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

    private MoonBookLink toLink(BookFileEntity file, MoonBookMatchEntity match, Folder folder, boolean accessible, MoonSyncSettings settings, long outdatedHighlights) {
        String title = title(file.getBook()).orElse(file.getFileName());
        MoonLinkState state;
        if (!accessible) {
            state = MoonLinkState.NO_ACCESS;
        } else if (match == null) {
            state = MoonLinkState.NOT_LINKED;
        } else if (folder.problem() != null) {
            state = MoonLinkState.FOLDER_UNAVAILABLE;
        } else {
            boolean isAwaited = isStillToBeStarted(match) && downloads.isAwaited(match.getUserId(), file.getId(), match.getMoonFileName(), settings);
            state = folder.books().contains(match.getMoonFileName()) ? MoonLinkState.LINKED : isAwaited ? MoonLinkState.WAITING_FOR_DOWNLOAD : MoonLinkState.MOON_FILE_MISSING;
        }
        return linkMapper.toDto(file, title, match, state, isSynced(file, settings), outdatedHighlights);
    }

    private static List<BookFileEntity> syncableFiles(BookEntity book) {
        Collection<BookFileEntity> files = book.getBookFiles();
        return files == null ? List.of() : files.stream()
                .filter(file -> file.isBookFormat() && SYNCABLE.contains(file.getBookType()))
                .toList();
    }

    private static GrimmoryBookFile toMatchable(BookFileEntity file, boolean accessible, Optional<MoonDownload> download) {
        BookEntity book = file.getBook();
        BookFileEntity primary = book.getPrimaryBookFile();
        return new GrimmoryBookFile(file.getId(), book.getId(), primary != null && file.getId().equals(primary.getId()), accessible,
                file.getFileName(), MoonDownloads.names(file, download), download.orElse(null));
    }

    private static MoonMatch toMatch(MoonBookMatchEntity match) {
        return new MoonMatch(match.getMoonFileName(), match.getBookFile().getId(), match.getMatchedBy());
    }

    private static Optional<String> title(BookEntity book) {
        return Optional.ofNullable(book.getMetadata()).map(BookMetadataEntity::getTitle).filter(title -> !title.isBlank());
    }
}
