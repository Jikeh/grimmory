package org.booklore.service.moonsync;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonSyncChoices;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.request.BookFileProgress;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.entity.MoonSyncStateEntity;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.repository.UserBookFileProgressRepository;
import org.booklore.repository.UserBookProgressRepository;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.moonsync.BookPlaces.InMoon;
import org.booklore.service.moonsync.BookPlaces.InReader;
import org.booklore.service.moonsync.MoonBookLinkService.RenamedPosition;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.position.epub.EpubCfi;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.booklore.service.progress.ReadingProgressService;
import org.booklore.service.progress.ReadingProgressService.TakenOver;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Reading progress between Moon+ and Grimmory.
 *
 * <p>Which side has news is told from what each was when they were last compared ({@link MoonSyncStateEntity}), not from
 * the times alone: Moon+ writes its position again without anyone having read, and Grimmory saves one whenever a book is
 * opened.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonProgressService {

    /** In percentage points: Moon+ no further into a book than this may have been reset, or its app installed again. The page's {@code skipped-as.ts} goes by it too. */
    private static final double START_OF_BOOK = 1;
    /** In percentage points: closer than this, both sides are near each other. */
    private static final double NEAR = 5;
    /** In percentage points: closer than this, the reader opens without asking which side to follow. */
    private static final double WORTH_ASKING = 1;
    /** How often a side's position may change meanwhile, before it is left to the next sync. */
    private static final int ATTEMPTS = 3;

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonSyncStateRepository stateRepository;
    private final PhoneHighlights phoneHighlights;
    private final UserBookFileProgressRepository progressRepository;
    private final UserBookProgressRepository bookProgressRepository;
    private final GrimmoryPlaces grimmoryPlaces;
    private final ReadingProgressService readingProgressService;
    private final MoonSyncHistory history;
    private final MoonDeviceId deviceId;
    private final MoonDownloads downloads;
    private final MoonWarningService warnings;
    private final MoonMadeFiles madeFiles;
    private final MoonNews news;
    private final TransactionTemplate transactionTemplate;

    /** One sync at a time per book file. A lock is forgotten once nobody holds it. */
    private final LoadingCache<Long, ReentrantLock> locks = Caffeine.newBuilder().weakValues().build(_ -> new ReentrantLock());

    /** By match, what a reader is asking about, so that the answer is kept also when Moon+'s folder can't be reached then. */
    private final Cache<Long, Question> questions = Caffeine.newBuilder().expireAfterWrite(Duration.ofDays(1)).build();

    /** Whether progress is synced for a format, as things are now. */
    static boolean isSynced(BookFileType type, MoonSyncSettings settings) {
        return settings.getProgress().isEnabled() && MoonBookLinkService.SYNCABLE.contains(type);
    }

    /** Whether Moon+'s exact place is taken over into a format, and not only the percentage, as things are now. */
    static boolean isTakenOverExactly(BookFileType type, MoonSyncSettings settings) {
        return isOn(settings.getProgress().getExactToGrimmory(), type);
    }

    /** Whether Grimmory's positions in a format are sent to Moon+, as things are now. */
    static boolean isSent(BookFileType type, MoonSyncSettings settings) {
        return isSynced(type, settings) && isOn(settings.getProgress().getExactToMoon(), type);
    }

    private static boolean isOn(MoonSyncSettings.Formats switches, BookFileType type) {
        return switch (type) {
            case EPUB -> switches.isEpub();
            case MOBI, AZW3 -> switches.isMobi();
            case PDF -> switches.isPdf();
            default -> false;
        };
    }

    /** Whether a book that Moon+ has nothing of may get its position file there once it is read on in Grimmory, as things are now. */
    static boolean canStart(BookFileType type, MoonSyncSettings settings) {
        return isSent(type, settings) && settings.getProgress().isStartInMoon() && !settings.getRunning().isDryRun();
    }

    /**
     * Whether someone has read on in a file that isn't linked, and so is somewhere to go on from in Moon+.
     *
     * @param firstRead as in {@link #syncAfterReading}
     */
    boolean isToBeStarted(MoonLinkedFile file, MoonSyncSettings settings, BookReadEvent firstRead) {
        Sync sync = new Sync(file, settings);
        return canStart(file.type(), settings) && sync.hasReadOnSince(firstRead) && sync.isNews(sync.grimmoryPlace());
    }

    /**
     * Takes over Moon+'s position if it is news.
     *
     * @return what was done or decided; empty when Moon+ has nothing new
     */
    List<MoonSyncHistoryEntry> pull(MoonLinkedFile link, MoonSyncSettings settings) {
        return sync(link, settings, false, null);
    }

    /**
     * {@link #pull}, and then sends Grimmory's position to Moon+ if that is the news.
     *
     * @return what was done or decided, in that order; empty when neither side has anything new
     */
    List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings) {
        return sync(link, settings, isSent(link.type(), settings), null);
    }

    /**
     * {@link #sync}, unless the file was only opened in Grimmory's reader: that saves a place too, at the time of opening, which
     * on a first sync would win over what was read in Moon+ before, if that is near.
     *
     * @param firstRead the first place saved in the file since the last such sync
     */
    List<MoonSyncHistoryEntry> syncAfterReading(MoonLinkedFile link, MoonSyncSettings settings, BookReadEvent firstRead) {
        return sync(link, settings, isSent(link.type(), settings), firstRead);
    }

    /**
     * {@link #sync}, without anyone having asked for this file. A place that was only opened isn't sent, and doesn't win over
     * Moon+'s either, although it was saved later: that is left to someone who reads on or asks. One that was read before it was
     * opened is sent, but only when Moon+ has nothing new. A place that was saved just now is left alone, too, as
     * {@link #syncAfterReading} is still to come and knows more.
     */
    List<MoonSyncHistoryEntry> syncUnasked(MoonLinkedFile link, MoonSyncSettings settings) {
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            Sync before = new Sync(link, settings);
            GrimmoryPlace grimmory = before.grimmoryPlace();
            boolean justSaved = isJustSaved(grimmory);
            if (!justSaved && !before.wasOnlyOpened(grimmory)) {
                return sync(link, settings);
            }
            boolean send = !justSaved && before.isOpenedUnsent() && isSent(link.type(), settings);
            Function<Sync, Optional<MoonSyncHistoryEntry>> pull = sync -> sync.pullUnlessOlder(justSaved);
            return sync(link, settings, send, null, pull, pull);
        } finally {
            lock.unlock();
        }
    }

    /** Whether the sync after reading may still have to look at it: a bit longer than it is planned for, as it can be late, and takes a while. */
    private static boolean isJustSaved(GrimmoryPlace grimmory) {
        Instant justNow = Instant.now().minus(MoonReadingListener.AFTER_LAST_PAGE).minus(Duration.ofMinutes(1));
        return grimmory.readAt() != null && grimmory.readAt().isAfter(justNow);
    }

    /**
     * What {@link #syncAfterReading} finds out about a file whose format isn't sent: whether someone read on, or only opened it. For
     * {@link #syncUnasked}. Leaves Moon+'s folder alone.
     */
    void noteReading(MoonLinkedFile link, MoonSyncSettings settings, BookReadEvent firstRead) {
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            withoutMoon(link, settings).noteWhetherReadOn(firstRead);
        } finally {
            lock.unlock();
        }
    }

    /** What someone can decide about the file's sync. */
    MoonSyncChoices choices(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!isSynced(link.type(), settings)) {
            return MoonSyncChoices.NONE;
        }
        return transactionTemplate.execute(_ -> new MoonSyncChoices(
                stateRepository.findById(link.matchId()).map(MoonSyncStateEntity::getSkippedPlace)
                        .flatMap(place -> history.lastSkipped(link, place)).stream().map(history::toDto).toList(),
                history.lastTakenOver(link).stream().map(history::toDto).toList()));
    }

    /**
     * Takes over the position of Moon+'s that was left alone.
     *
     * @param entryId of the history, which has to be what {@link #choices} still gives
     * @return as {@link #sync}; empty when there is no such choice any more
     */
    List<MoonSyncHistoryEntry> useMoon(MoonLinkedFile link, MoonSyncSettings settings, long entryId) {
        return choose(link, settings, MoonSyncChoices::skipped, entryId, () -> sync(link, settings, false, null, Sync::useMoon));
    }

    /** As {@link #useMoon}, but keeps Grimmory's position, and sends it to Moon+ if its format is sent. */
    List<MoonSyncHistoryEntry> keepGrimmory(MoonLinkedFile link, MoonSyncSettings settings, long entryId) {
        return choose(link, settings, MoonSyncChoices::skipped, entryId,
                () -> sync(link, settings, isSent(link.type(), settings), null, Sync::keepGrimmory));
    }

    /**
     * Brings Grimmory back to where it was before it took over Moon+'s position, and sends that to Moon+ if its format is sent
     * and Moon+ hasn't moved on. When Moon+'s folder can't be reached, it gets it with the next {@link #sync}.
     *
     * @param entryId of the history, which has to be what {@link #choices} still gives
     * @return what was done; empty when there is no such choice any more
     */
    List<MoonSyncHistoryEntry> undo(MoonLinkedFile link, MoonSyncSettings settings, long entryId) {
        return choose(link, settings, MoonSyncChoices::undoable, entryId, () -> {
            List<MoonSyncHistoryEntry> undone = sync(link, settings, false, null, Sync::undo);
            boolean send = isSent(link.type(), settings) && undone.stream().anyMatch(entry -> entry.result() == MoonSyncResult.UNDONE && !entry.dryRun());
            return send ? Stream.concat(undone.stream(), sync(link, settings, true, null, Sync::lookOnly).stream()).toList() : undone;
        });
    }

    /**
     * {@link #pull} for Grimmory's reader, which is about to open the file. Moon+'s position isn't taken over yet when it is
     * well away from there, or would be left alone: someone is to choose between {@link #jump} and {@link #stay}.
     *
     * @param opening    the place that the reader opens, by what it knows; or where it is, when it was open all along
     * @param stayedOpen whether it was
     */
    ReaderOpened openReader(MoonLinkedFile link, MoonSyncSettings settings, BookReadEvent.Place opening, boolean stayedOpen) {
        GrimmoryPlace place = opening.percent() == null ? GrimmoryPlace.UNREAD : GrimmoryPlace.of(opening);
        // Without waiting for another sync: the undo itself can still be trying to tell Moon+.
        Optional<MoonReaderPlace> afterUndo = new Sync(link, settings).placeAfterUndo(place);
        if (afterUndo.isPresent()) {
            return new ReaderOpened(afterUndo, List.of());
        }
        AtomicReference<MoonReaderPlace> found = new AtomicReference<>();
        List<MoonSyncHistoryEntry> entries = sync(link, settings, false, null, sync -> sync.openReader(place, stayedOpen, found::set));
        return new ReaderOpened(Optional.ofNullable(found.get()), entries);
    }

    /**
     * @param place   Moon+'s, which the reader has to know of, or Grimmory's after an undo; empty when it can open its own
     * @param entries what was done or decided
     */
    record ReaderOpened(Optional<MoonReaderPlace> place, List<MoonSyncHistoryEntry> entries) {
    }

    /**
     * Takes over the position of Moon+'s that the reader asked about, also when Moon+'s folder can't be reached. If Moon+ has moved
     * on since, that is still to be decided.
     *
     * @param moonPlace {@link MoonReaderPlace#moonPlace}
     */
    List<MoonSyncHistoryEntry> jump(MoonLinkedFile link, MoonSyncSettings settings, String moonPlace) {
        // Another sync can take long, and the reader doesn't wait for this one forever.
        GrimmoryPlace before = new Sync(link, settings).grimmoryPlace();
        return sync(link, settings, false, null, sync -> sync.jump(moonPlace, before));
    }

    /**
     * Keeps Grimmory's position instead of the one of Moon+'s that the reader asked about, and sends it if its format is sent:
     * with the next {@link #sync} when Moon+'s folder can't be reached. If a sync outside the reader has taken Moon+'s over
     * meanwhile, that is undone. If Moon+ has moved on since, that is still to be decided, and nothing is sent.
     *
     * @param moonPlace {@link MoonReaderPlace#moonPlace}
     */
    List<MoonSyncHistoryEntry> stay(MoonLinkedFile link, MoonSyncSettings settings, String moonPlace) {
        return sync(link, settings, isSent(link.type(), settings), null, sync -> sync.stay(moonPlace));
    }

    /** The reader opens every e-book file of a book where the one read last is, but a PDF where that was read itself. */
    private boolean opensWhereItWasRead(MoonLinkedFile link) {
        if (link.isPdf()) {
            return true;
        }
        BookReadEvent.Place inFile = progressRepository.findByUserIdAndBookFileId(link.userId(), link.bookFileId()).map(BookReadEvent.Place::of).orElse(null);
        BookReadEvent.Place shared = sharedPlace(link);
        return inFile == null || Objects.equals(inFile.position(), shared.position()) && (inFile.position() != null || Objects.equals(inFile.percent(), shared.percent()));
    }

    /** Where the reader opens the file: the e-book files of a book share that. */
    private BookReadEvent.Place sharedPlace(MoonLinkedFile link) {
        return bookProgressRepository.findByUserIdAndBookId(link.userId(), link.bookId())
                .map(progress -> BookReadEvent.Place.shared(progress, link.type())).orElse(BookReadEvent.Place.NONE);
    }

    /** The page can show a choice that a sync has settled meanwhile. */
    private List<MoonSyncHistoryEntry> choose(MoonLinkedFile link, MoonSyncSettings settings, Function<MoonSyncChoices, List<MoonSyncHistoryEntry>> offered,
                                              long entryId, Supplier<List<MoonSyncHistoryEntry>> choice) {
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            boolean open = offered.apply(choices(link, settings)).stream().anyMatch(entry -> entry.id() == entryId);
            return open ? choice.get() : List.of();
        } finally {
            lock.unlock();
        }
    }

    private List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings, boolean send, @Nullable BookReadEvent firstRead) {
        return sync(link, settings, send, firstRead, Sync::pull);
    }

    private List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings, boolean send, @Nullable BookReadEvent firstRead,
                                            Function<Sync, Optional<MoonSyncHistoryEntry>> beforeSending) {
        return sync(link, settings, send, firstRead, beforeSending, Sync::pull);
    }

    /**
     * @param beforeSending what to do before Grimmory's position may be sent, which it isn't when this takes over Moon+'s
     * @param again         the same when a side has changed before it was sent
     */
    private List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings, boolean send, @Nullable BookReadEvent firstRead,
                                            Function<Sync, Optional<MoonSyncHistoryEntry>> beforeSending,
                                            Function<Sync, Optional<MoonSyncHistoryEntry>> again) {
        if (!isSynced(link.type(), settings)) {
            return List.of();
        }
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            Findings findings = new Findings();
            sync(link, settings, send, firstRead, beforeSending, again, findings);
            warnings.settle(link, () -> whatIsWrong(link, settings, findings));
            return findings.entries;
        } finally {
            lock.unlock();
        }
    }

    private void sync(MoonLinkedFile link, MoonSyncSettings settings, boolean send, @Nullable BookReadEvent firstRead,
                      Function<Sync, Optional<MoonSyncHistoryEntry>> beforeSending, Function<Sync, Optional<MoonSyncHistoryEntry>> again,
                      Findings findings) {
        List<MoonSyncHistoryEntry> entries = findings.entries;
        MoonSyncDirection direction = MoonSyncDirection.TO_GRIMMORY;
        try {
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                direction = MoonSyncDirection.TO_GRIMMORY;
                Sync sync = new Sync(link, settings, findings, true);
                if (firstRead != null && !sync.noteWhetherReadOn(firstRead)) {
                    return;
                }
                Optional<MoonSyncHistoryEntry> done = (attempt == 0 ? beforeSending : again).apply(sync);
                done.ifPresent(entries::add);
                boolean applied = done.filter(entry -> entry.result() == MoonSyncResult.APPLIED).isPresent();
                findings.nothingLeftToSend = applied || done.filter(entry -> entry.result() == MoonSyncResult.ALREADY_THERE).isPresent();
                if (!send || sync.sendsNothing || applied) {
                    return;
                }
                direction = MoonSyncDirection.TO_MOON;
                Outcome pushed = sync.push();
                pushed.entry().ifPresent(entries::add);
                findings.nothingLeftToSend = pushed.done();
                if (pushed.done()) {
                    return;
                }
            }
            log.debug("Moon+ sync: left the position of '{}' to the next sync, as Moon+'s keeps changing", link.moonFileName());
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't sync the position of '{}' {} ({}): {}", link.moonFileName(), direction, e.getProblem(), e.getMessage());
            history.add(link.bookFileId(), entry(link, settings, direction, MoonSyncResult.FAILED).problem(e.getProblem()).build())
                    .ifPresent(entries::add);
            findings.unsent = send && direction == MoonSyncDirection.TO_GRIMMORY && isUnsent(link, settings, firstRead);
        } catch (MoonFormatException e) {
            log.warn("Moon+ sync: the file of '{}' holds no position in an e-book: {}", link.moonFileName(), e.getMessage());
            history.add(link.bookFileId(), entry(link, settings, direction, MoonSyncResult.UNREADABLE).build()).ifPresent(entries::add);
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing the position of '{}' {} failed", link.moonFileName(), direction, e);
            history.add(link.bookFileId(), entry(link, settings, direction, MoonSyncResult.FAILED).build()).ifPresent(entries::add);
        }
    }

    // ---- Under another name ----

    /** Does something while no sync of a file's position runs. */
    <T> T withoutSync(MoonLinkedFile link, Supplier<T> action) {
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Whether it was decided about what the position file has, if there is one that may be renamed. That moves its time, so what is news in it would count as read just now.
     */
    boolean isSettled(MoonLinkedFile link, MoonStore store, MoonSyncSettings settings) {
        return !isSent(link.type(), settings) || store.find(MoonFile.positionName(link.moonFileName())).filter(file -> !news.isSettled(link, file)).isEmpty();
    }

    /**
     * Gives the position file the name that the phone has the book by now. It holds the same place, but by the device that Grimmory's are from: Moon+ doesn't ask about
     * one of its own. When there is no place yet to put there, one that Grimmory made for another book goes: the phone has this book under the name now.
     *
     * @return the file under that name, also when it was renamed before and the answer got lost; empty when there is none, or it changed meanwhile, or none may be written
     */
    Optional<RenamedPosition> rename(MoonLinkedFile link, String newName, MoonStore store, MoonSyncSettings settings) {
        if (!isSent(link.type(), settings)) {
            return Optional.empty();
        }
        MoonFile before = store.find(MoonFile.positionName(link.moonFileName())).orElse(null);
        MoonFile there = store.find(MoonFile.positionName(newName)).orElse(null);
        // Moon+ can have written another place since it was settled.
        if (before == null ? there == null : !news.isSettled(link, before)) {
            return Optional.empty();
        }
        if (before == null && madeFiles.isMadeForAnother(link.named(newName), there) && !stateRepository.existsById(link.matchId())) {
            store.read(there.name()).filter(there::has).map(content -> MoonPosition.parse(new String(content, StandardCharsets.UTF_8)))
                    .ifPresent(position -> madeFiles.replace(link.named(newName), store, there, position.atStart().serialize().getBytes(StandardCharsets.UTF_8)));
            return Optional.empty();
        }
        Optional<String> place = before != null ? store.read(before.name()).filter(before::has).map(content -> new String(content, StandardCharsets.UTF_8))
                : stateRepository.findById(link.matchId()).map(MoonSyncStateEntity::getMoonPosition);
        return place.map(MoonPosition::parse).flatMap(position -> {
            byte[] content = position.withDeviceId(deviceFor(position, store, settings)).serialize().getBytes(StandardCharsets.UTF_8);
            if (there == null) {
                return madeFiles.rename(link, store, before, newName, null, content);
            }
            return DigestUtils.md5DigestAsHex(content).equals(there.md5()) ? Optional.of(there) : madeFiles.replace(link.named(newName), store, there, content);
        }).map(RenamedPosition::new);
    }

    private String deviceFor(MoonPosition position, MoonStore store, MoonSyncSettings settings) {
        return switch (settings.getProgress().getDeviceId()) {
            case GRIMMORY -> deviceId.own();
            case BORROWED -> deviceId.borrowed(store, position).orElse(position.deviceId());
        };
    }

    /** To look at Grimmory's side while Moon+'s folder can't be reached, or is to be left alone. */
    private Sync withoutMoon(MoonLinkedFile link, MoonSyncSettings settings) {
        return new Sync(link, settings, new Findings(), false);
    }

    /** Whether Grimmory's position would have been sent, if looking at Moon+'s first hadn't failed. */
    private boolean isUnsent(MoonLinkedFile link, MoonSyncSettings settings, @Nullable BookReadEvent firstRead) {
        try {
            Sync sync = withoutMoon(link, settings);
            return (firstRead == null || sync.noteWhetherReadOn(firstRead)) && sync.isUnsent();
        } catch (RuntimeException e) {
            log.warn("Moon+ sync: can't tell whether the position of '{}' is still to be sent: {}", link.moonFileName(), e.toString());
            return false;
        }
    }

    /**
     * What a sync says about the warnings there can be. Not what a dry run would do, only that it fails; and nothing it does
     * settles one about sending, as nothing is sent.
     */
    private Map<MoonWarningKind, Optional<Cause>> whatIsWrong(MoonLinkedFile link, MoonSyncSettings settings, Findings findings) {
        Map<MoonWarningKind, Optional<Cause>> found = new EnumMap<>(MoonWarningKind.class);
        Optional<Cause> pullFailed = findings.cause(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult::isFailure);
        if (pullFailed.isPresent() || findings.sawFolder) {
            found.put(MoonWarningKind.PULL_FAILED, pullFailed);
        }
        found.putAll(MoonWarningService.aboutFolder(findings.entries, findings.sawFolder));
        if (!settings.getRunning().isDryRun()) {
            // Opening the book's page later shows that Moon+ can be read again, but doesn't send anything.
            Optional<Cause> pushFailed = findings.unsent ? pullFailed : findings.cause(MoonSyncDirection.TO_MOON, MoonSyncResult::isFailure);
            Optional<Cause> pushSkipped = findings.cause(MoonSyncDirection.TO_MOON,
                    result -> result == MoonSyncResult.UNRESOLVABLE && !findings.onlyPercentKnown || result == MoonSyncResult.NO_DEVICE_ID);
            if (pushFailed.isPresent() || findings.nothingLeftToSend) {
                found.put(MoonWarningKind.PUSH_FAILED, pushFailed);
                found.put(MoonWarningKind.PUSH_SKIPPED, pushSkipped);
            }
        }
        found.put(MoonWarningKind.POSITION_SKIPPED, choices(link, settings).skipped().stream().findFirst().map(Cause::of));
        return found;
    }

    private static MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(MoonLinkedFile link, MoonSyncSettings settings,
                                                                            MoonSyncDirection direction, MoonSyncResult result) {
        return MoonSyncHistoryEntity.builder().userId(link.userId()).direction(direction).kind(MoonSyncKind.PROGRESS)
                .result(result).moonFileName(link.moonFileName()).dryRun(settings.getRunning().isDryRun());
    }

    /** Of what a pull did: whether Grimmory is where Moon+ is by now. */
    private static boolean isTakenOver(MoonSyncHistoryEntry entry) {
        return entry.result() == MoonSyncResult.APPLIED && !entry.dryRun();
    }

    /** The database keeps no more, so neither may what is compared with it. */
    private static Instant toMillis(Instant time) {
        return time.truncatedTo(ChronoUnit.MILLIS);
    }

    /** What a sync did and found out, in as many attempts as it took, also when it failed on the way. */
    private static final class Findings {

        private final List<MoonSyncHistoryEntry> entries = new ArrayList<>();
        /** Moon+'s folder answered. */
        private boolean sawFolder;
        /** Grimmory's position was sent, or needn't be, or can't be. */
        private boolean nothingLeftToSend;
        /** It was to be sent, but looking at Moon+'s first failed. */
        private boolean unsent;
        /** It wasn't sent because it is only a percentage, as after reading on a Kobo or in KOReader. Nothing is wrong then. */
        private boolean onlyPercentKnown;

        Optional<Cause> cause(MoonSyncDirection direction, Predicate<MoonSyncResult> isOne) {
            return entries.stream().filter(entry -> entry.direction() == direction && isOne.test(entry.result())).findFirst().map(Cause::of);
        }
    }

    /** @param file as it was when {@code moon} was read from it */
    private record Question(MoonFile file, MoonPlace moon) {
    }

    /** @param done false when a side changed since the decision, so it has to be made again */
    private record Outcome(boolean done, Optional<MoonSyncHistoryEntry> entry) {

        static final Outcome NOTHING_TO_DO = new Outcome(true, Optional.empty());
        static final Outcome OUTDATED = new Outcome(false, Optional.empty());

        static Outcome done(Optional<MoonSyncHistoryEntry> entry) {
            return new Outcome(true, entry);
        }
    }

    /**
     * One sync of one book file: {@link #pull}, or what someone chose instead, and then, unless that took over Moon+'s
     * position, maybe {@link #push}.
     */
    private final class Sync {

        private final MoonLinkedFile link;
        private final MoonSyncSettings settings;
        private final Findings findings;
        private final boolean dryRun;
        private final boolean exact;
        /** Opened when it is needed first: an undo works without Moon+'s folder. */
        private @Nullable MoonStore store;
        private @Nullable MoonSyncStateEntity state;
        /** Moon+'s position in the state. */
        private @Nullable MoonPosition last;
        /** Moon+'s file when the pull looked for it. */
        private @Nullable MoonFile file;
        /** Null when it can't be read. */
        private @Nullable BookPlaces book;
        private PlaceComparison places = PlaceComparison.BY_PERCENT;
        /** Grimmory's position may have been saved by opening the file, so its time says nothing. */
        private boolean onlyOpened;
        /** What was chosen leaves nothing to send, or it is left open which side is to be kept. */
        private boolean sendsNothing;

        /** Whether Moon+'s highlights may be read to compare places in the book. */
        private final boolean withMoon;

        /** For what is done before a sync. */
        Sync(MoonLinkedFile link, MoonSyncSettings settings) {
            this(link, settings, new Findings(), true);
        }

        Sync(MoonLinkedFile link, MoonSyncSettings settings, Findings findings, boolean withMoon) {
            this.link = link;
            this.settings = settings;
            this.findings = findings;
            this.withMoon = withMoon;
            this.dryRun = settings.getRunning().isDryRun();
            this.exact = isTakenOverExactly(link.type(), settings);
            stateRepository.findById(link.matchId()).ifPresent(this::know);
        }

        private MoonStore store() {
            if (store == null) {
                store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
            }
            return store;
        }

        private void know(MoonSyncStateEntity known) {
            state = known;
            last = MoonPosition.parse(known.getMoonPosition());
        }

        // ---- From Moon+ ----

        Optional<MoonSyncHistoryEntry> pull() {
            return pull(this::decide);
        }

        /**
         * As {@link #pull}, but decides nothing when Grimmory's position is the newer one, and then sends nothing either.
         *
         * @param justSaved whether the sync after reading is still to come, which then decides about an old place of Moon+'s, too.
         *                  Otherwise the file was only opened, and someone is to be asked about that
         */
        Optional<MoonSyncHistoryEntry> pullUnlessOlder(boolean justSaved) {
            onlyOpened = !justSaved;
            return pull((moon, grimmory) -> {
                MoonSyncResult result = decide(moon, grimmory);
                sendsNothing = result == MoonSyncResult.GRIMMORY_NEWER
                        || justSaved && result == MoonSyncResult.STALE && isGrimmoryNewer(moon, grimmory);
                return sendsNothing ? null : result;
            });
        }

        /** @param decision null for nothing to do */
        private Optional<MoonSyncHistoryEntry> pull(BiFunction<MoonPlace, GrimmoryPlace, @Nullable MoonSyncResult> decision) {
            MoonPlace moon = findNews();
            if (moon != null) {
                return decideAndCommit(moon, grimmory -> decision.apply(moon, grimmory));
            }
            return file == null ? Optional.empty() : withoutNews();
        }

        /** Moon+'s position if it isn't the one that both sides were last compared at. Null without {@link #file}, too. */
        private @Nullable MoonPlace findNews() {
            findFile();
            if (file == null || last != null && isLastSeen(file)) {
                return null;
            }
            if (madeFiles.forgetIfMoonWrote(link, file)) {
                // It can have opened the book before the file was there, and then written its own place over it.
                matchRepository.setPlaceUnknown(link.matchId(), link.moonFileName(), true);
            }
            MoonPosition position = read().orElse(null);
            if (position == null) {
                file = null;
                return null;
            }
            // At the end of the book Moon+ can say 100% later than it shows the last page.
            boolean finished = last != null && last.percent() < 100 && position.percent() == 100;
            if ((isLastPlace(position) || isWhereItWasSent(position)) && !finished) {
                remember(position);
                if (state.isInStep()) {
                    // Not when it is Moon+'s own place again that was left alone.
                    markPlaceKnown();
                }
                return null;
            }
            return convert(position);
        }

        private Optional<MoonSyncHistoryEntry> withoutNews() {
            if (state.getSkippedPlace() == null) {
                return addMissingPosition();
            }
            settleSkipped();
            return Optional.empty();
        }

        private MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(MoonSyncResult result) {
            return MoonProgressService.entry(link, settings, MoonSyncDirection.TO_GRIMMORY, result);
        }

        private boolean isLastSeen(MoonFile file) {
            return state.getMoonMd5().equals(file.md5()) && state.getMoonModifiedAt().equals(toMillis(file.modifiedAt()));
        }

        private boolean isLastPlace(MoonPosition position) {
            return last != null && MoonPlace.keyOf(last).equals(MoonPlace.keyOf(position));
        }

        /** Moon+ went to the position it was sent, and gives it as the start of its own line. Nobody has read on there. */
        private boolean isWhereItWasSent(MoonPosition position) {
            return last != null && MoonPlace.isNearby(MoonPlace.keyOf(last), position) && placesSent().contains(MoonPlace.keyOf(last));
        }

        /** Moon+ wrote the same position again, or the start of the line that a sent one is in. */
        private void remember(MoonPosition position) {
            changeState(known -> {
                seen(known);
                // It can be back from an old place that was left alone, to one that was left alone before that.
                boolean leftAlone = isLastPlace(position) && !known.isInStep() && !known.isOverwriteMoon() && history.wasLastLeftAlone(link);
                known.setSkippedPlace(leftAlone ? MoonPlace.keyOf(position) : null);
            });
        }

        // ---- In Grimmory's reader ----

        /**
         * As {@link #pull}, but leaves a position to {@code found} that someone is to be asked about first. One that needs no
         * question and was taken over goes there, too: the reader is about to open the place before it.
         *
         * @param openedAt   where the reader opens the book, by what it knows
         * @param stayedOpen whether the reader is there since before this
         */
        Optional<MoonSyncHistoryEntry> openReader(GrimmoryPlace openedAt, boolean stayedOpen, Consumer<MoonReaderPlace> found) {
            GrimmoryPlace opening = withItsPercent(openedAt);
            MoonPlace moon = findNews();
            if (file == null) {
                return Optional.empty();
            }
            if (moon == null) {
                Optional<MoonSyncHistoryEntry> done = withoutNews();
                lookBack(opening, stayedOpen, done.filter(MoonProgressService::isTakenOver).isPresent()).ifPresent(found);
                return done;
            }
            MoonSyncResult result = decide(moon, grimmoryPlace());
            if (isToBeAsked(moon, opening, result)) {
                found.accept(readerPlace(moon, opening, true, result));
                return Optional.empty();
            }
            Optional<MoonSyncHistoryEntry> done = decideAndCommit(moon, grimmory -> decide(moon, grimmory));
            if (done.filter(MoonProgressService::isTakenOver).isPresent()) {
                found.accept(readerPlace(moon, opening, false, null));
            }
            return done;
        }

        /** Where Grimmory is instead, if the reader is still at a page that was undone: it saved that before, and doesn't know of the undo. */
        Optional<MoonReaderPlace> placeAfterUndo(GrimmoryPlace reader) {
            if (reader.position() == null || isStored(reader) || !history.wasLeftByUndo(link, reader.position())) {
                return Optional.empty();
            }
            GrimmoryPlace opened = link.isPdf() ? grimmoryPlace() : GrimmoryPlace.of(sharedPlace(link));
            GrimmoryPlace now = opened.exists() ? opened : GrimmoryPlace.UNREAD;
            return Optional.of(MoonReaderPlace.afterUndo(cfiOf(now.position()), pageOf(now.position()), now.percent()));
        }

        private @Nullable String cfiOf(@Nullable String position) {
            return link.isPdf() ? null : position;
        }

        private @Nullable Integer pageOf(@Nullable String position) {
            return link.isPdf() && position != null ? Integer.valueOf(position) : null;
        }

        /**
         * What the reader has to know although Moon+ has nothing new: its position was left alone, and nobody chose a side yet;
         * or it was taken over, and the reader still knows the place before that, or saved it again since. One that stayed open can know
         * an older place still, from before someone read on in another reader.
         *
         * @param completed whether Grimmory only just got the exact place, which the reader can't know yet
         */
        private Optional<MoonReaderPlace> lookBack(GrimmoryPlace opening, boolean stayedOpen, boolean completed) {
            if (state.getSkippedPlace() != null) {
                return history.lastSkipped(link, state.getSkippedPlace()).flatMap(skipped -> read().filter(this::isSkipped).map(this::convert)
                        .filter(moon -> isToBeAsked(moon, opening, skipped.getResult())).map(moon -> readerPlace(moon, opening, true, skipped.getResult())));
            }
            if (!state.isInStep() || state.getGrimmoryPercent() == null) {
                return Optional.empty();
            }
            boolean near = Math.abs(opening.percent() - state.getGrimmoryPercent()) <= WORTH_ASKING;
            if (near && !completed && isStored(opening)) {
                return Optional.empty();
            }
            MoonPlace moon = convert(last);
            boolean wentOnWithoutIt = stayedOpen && !isStored(opening);
            if (wentOnWithoutIt && hasChanged(grimmoryPlace())) {
                // Someone read on in another reader since: Moon+'s place is the older one.
                return Optional.empty();
            }
            boolean ask = isToBeAsked(moon, opening, MoonSyncResult.APPLIED);
            // Without a question only from a place that is known: another can also be a page that couldn't be saved.
            return isFromBeforePull(opening) || completed && !ask || wentOnWithoutIt && ask ? Optional.of(readerPlace(moon, opening, ask, null)) : Optional.empty();
        }

        /** The reader knows the percentage of the file read last, which can be another one that it doesn't open there. */
        private GrimmoryPlace withItsPercent(GrimmoryPlace opening) {
            if (opening.position() == null) {
                return opening;
            }
            // A page of a PDF says nothing in another file, as a comic.
            Stream<GrimmoryPlace> inFiles = progressRepository.findByUserIdAndBookFileBookIdIn(link.userId(), List.of(link.bookId())).stream()
                    .filter(progress -> !link.isPdf() || progress.getBookFile().getId() == link.bookFileId()).map(GrimmoryPlace::of);
            return Stream.concat(inFiles, history.lastTakenOver(link).stream().map(GrimmoryPlace::before))
                    .filter(place -> place.exists() && opening.position().equals(place.position())).findFirst().orElse(opening);
        }

        /** The reader knows the percentage rounded. */
        private boolean isStored(GrimmoryPlace opening) {
            GrimmoryPlace stored = grimmoryPlace();
            return Objects.equals(opening.position(), stored.position())
                    && (opening.position() != null || PlaceComparison.isSamePercent(opening.percent(), stored.exists() ? stored.percent() : 0));
        }

        private boolean isToBeAsked(MoonPlace moon, GrimmoryPlace opening, MoonSyncResult result) {
            return !places.isSamePlace(opening, moon) && !places.isAtTopOf(opening, moon)
                    && (result.isLeftAlone() || Math.abs(places.percentBehind(moon, opening)) > WORTH_ASKING);
        }

        private MoonReaderPlace readerPlace(MoonPlace moon, GrimmoryPlace opening, boolean ask, @Nullable MoonSyncResult result) {
            if (ask) {
                questions.put(link.matchId(), new Question(file, moon));
            }
            // Not where another file of the book was read: that goes to Moon+ once someone reads on from there.
            Optional<GrimmoryPlace> undone = takenOverFrom(moon.key()).map(GrimmoryPlace::before);
            GrimmoryPlace kept = undone.orElseGet(this::grimmoryPlace);
            boolean readerPlaceKept = Objects.equals(kept.position(), opening.position());
            boolean readHere = kept.position() != null && (undone.isPresent() ? readerPlaceKept && !places.isAtStart(kept) : isReadHere(kept));
            boolean pagesSent = isSent(link.type(), settings) && book != null && book.isSameEdition(moon.position());
            boolean sent = pagesSent && readHere && book.toMoon(kept.position(), moon.position()).isPresent();
            String place = exact && moon.place() != null ? moon.place().position() : null;
            return new MoonReaderPlace(false, ask, moon.key(), cfiOf(place), pageOf(place),
                    (float) moon.percent(), book == null ? null : book.chapterTitle(moon.position()).orElse(null), file.modifiedAt(),
                    result != null && result.isLeftAlone() ? result : null, opening.percent(), readerPlaceKept, sent, pagesSent, dryRun);
        }

        /** @param before where Grimmory was when someone chose this: if they have read on since, the newer place wins */
        Optional<MoonSyncHistoryEntry> jump(String asked, GrimmoryPlace before) {
            loadPlaces();
            return askedAbout(asked).flatMap(moon -> decideAndCommit(moon, grimmory -> grimmory.equals(before)
                    ? ifSamePlace(moon, grimmory).orElse(MoonSyncResult.APPLIED) : decide(moon, grimmory)));
        }

        Optional<MoonSyncHistoryEntry> stay(String asked) {
            loadPlaces();
            Optional<MoonSyncHistoryEntry> kept = takenOverFrom(asked).isPresent() ? undo() : askedAbout(asked).flatMap(this::keepGrimmory);
            if (kept.isEmpty() || !isReadHere(grimmoryPlace())) {
                sendsNothing = true;
                if (kept.isPresent()) {
                    changeState(known -> known.setOverwriteMoon(false));
                }
            } else if (isSent(link.type(), settings)) {
                // Only now, so that the answer is kept if this fails.
                findFile();
                if (file != null && !isLastSeen(file)) {
                    read().filter(this::isLastPlace).ifPresent(this::remember);
                }
            }
            return kept;
        }

        /** Moon+'s position that the reader asked about. After a restart, or a sync since, only if Moon+ is still there. */
        private Optional<MoonPlace> askedAbout(String asked) {
            Question question = questions.getIfPresent(link.matchId());
            if (question != null && question.moon().key().equals(asked)) {
                file = question.file();
                return Optional.of(question.moon());
            }
            return lookAtMoon().filter(now -> MoonPlace.keyOf(now).equals(asked)).map(this::convert);
        }

        /**
         * Whether the reader opens the file at a place that was read in it. It can also be where another file of the book was read,
         * or the start: that goes to Moon+ once someone reads on from there.
         */
        private boolean isReadHere(GrimmoryPlace grimmory) {
            return grimmory.exists() && opensWhereItWasRead(link) && !places.isAtStart(grimmory);
        }

        /** The sync that brought Grimmory to a place of Moon+'s, if it is still there. */
        private Optional<MoonSyncHistoryEntity> takenOverFrom(String moonPlace) {
            GrimmoryPlace grimmory = grimmoryPlace();
            boolean there = state != null && state.isInStep() && MoonPlace.keyOf(last).equals(moonPlace)
                    && grimmory.isExactly(GrimmoryPlace.of(state));
            return there ? history.lastTakenOver(link).filter(entry -> moonPlace.equals(entry.getMoonPlace())) : Optional.empty();
        }

        // ---- What someone chose ----

        /** If Moon+ has moved on since, that is looked at as in any sync. */
        Optional<MoonSyncHistoryEntry> useMoon() {
            Optional<MoonPosition> now = lookAtMoon();
            return now.filter(this::isSkipped).isPresent() ? now.flatMap(position -> decideAndCommit(convert(position), _ -> MoonSyncResult.APPLIED)) : pull();
        }

        /** Whatever Moon+ has by now: someone wants what Grimmory has. */
        Optional<MoonSyncHistoryEntry> keepGrimmory() {
            MoonPosition position = lookAtMoon().orElse(null);
            return position == null ? keepWithoutMoon() : keepGrimmory(convert(position));
        }

        private Optional<MoonSyncHistoryEntry> keepGrimmory(MoonPlace moon) {
            return decideAndCommit(moon, _ -> MoonSyncResult.KEPT);
        }

        /** Moon+'s file is gone from its folder: only a place that was left alone before is still there to decide about. */
        private Optional<MoonSyncHistoryEntry> keepWithoutMoon() {
            if (state == null || state.getSkippedPlace() == null) {
                return Optional.empty();
            }
            return transactionTemplate.execute(_ -> history.lastSkipped(link, state.getSkippedPlace()).filter(_ -> isStillLinked()).flatMap(skipped -> {
                GrimmoryPlace grimmory = grimmoryPlace();
                changeState(known -> {
                    known.setInStep(false);
                    known.setOverwriteMoon(true);
                    known.setSkippedPlace(null);
                });
                forgetOnlyOpened();
                return history.add(link.bookFileId(), entry(MoonSyncResult.KEPT).moonPlace(skipped.getMoonPlace())
                        .grimmoryPosition(grimmory.position()).grimmoryPercent(grimmory.percent()).bookPercent(percentInOtherFile(Instant.now()))
                        .incomingPosition(skipped.getIncomingPosition()).incomingPercent(skipped.getIncomingPercent()).build());
            }));
        }

        private Optional<MoonPosition> lookAtMoon() {
            findFile();
            return file == null ? Optional.empty() : read();
        }

        private Optional<MoonPosition> read() {
            return store().read(file.name()).map(link::positionIn);
        }

        /** Finds Moon+'s file without looking for news in it. */
        Optional<MoonSyncHistoryEntry> lookOnly() {
            findFile();
            return Optional.empty();
        }

        private void findFile() {
            file = store().find(MoonFile.positionName(link.moonFileName())).orElse(null);
            findings.sawFolder = true;
        }

        private boolean isSkipped(MoonPosition position) {
            return MoonPlace.keyOf(position).equals(state.getSkippedPlace());
        }

        /**
         * Reading on in Grimmory settles which side is to be kept, also when that isn't sent. Then Moon+'s place is one that
         * is known, so it isn't left alone once more when Moon+ writes it again.
         */
        private void settleSkipped() {
            MoonSyncHistoryEntity skipped = history.lastSkipped(link, state.getSkippedPlace()).orElse(null);
            if (skipped == null) {
                return;
            }
            GrimmoryPlace grimmory = grimmoryPlace();
            boolean inOtherFile = skipped.getBookPercent() != null;
            GrimmoryPlace then = inOtherFile ? new GrimmoryPlace(null, skipped.getBookPercent(), null) : GrimmoryPlace.before(skipped);
            Float percentThere = inOtherFile ? percentInOtherFile(Instant.now()) : null;
            GrimmoryPlace now = percentThere == null ? grimmory : new GrimmoryPlace(null, percentThere, null);
            if (now.isExactly(then)) {
                return;
            }
            loadBook();
            if (places.isElsewhere(now, then) && !isFromBeforePull(grimmory)) {
                read().filter(this::isSkipped).ifPresent(position -> transactionTemplate.executeWithoutResult(_ -> {
                    if (isStillLinked()) {
                        MoonSyncStateEntity known = newState(file, position, grimmory);
                        // The progress can also have been reset.
                        known.setOverwriteMoon(grimmory.exists() && !places.isAtStart(grimmory));
                        replaceState(known);
                        if (!isSent(link.type(), settings)) {
                            // As when someone keeps Grimmory's place.
                            markPlaceKnown();
                        }
                    }
                }));
            }
        }

        Optional<MoonSyncHistoryEntry> undo() {
            return transactionTemplate.execute(_ -> {
                MoonSyncHistoryEntity undone = history.lastTakenOver(link).orElse(null);
                if (undone == null || !isStillLinked()) {
                    return Optional.empty();
                }
                GrimmoryPlace now = grimmoryPlace();
                Float shownNow = percentInOtherFile(Instant.now());
                GrimmoryPlace before = GrimmoryPlace.before(undone);
                // Where the reader opens a book nobody read, so that opening it isn't reading on.
                GrimmoryPlace restored = before.exists() ? before : GrimmoryPlace.UNREAD;
                if (!dryRun) {
                    BookFileProgress progress = before.exists() ? new BookFileProgress(link.bookFileId(), before.position(), null, before.percent(), null, null) : null;
                    readingProgressService.restoreFileProgress(link.userId(), link.bookId(), link.bookFileId(), progress,
                            new TakenOver(undone.getCreatedAt(), undone.getReadAt(), undone.getReadBefore(), undone.getStatusBefore()));
                }
                changeState(known -> {
                    known.setGrimmoryPosition(restored.position());
                    known.setGrimmoryPercent(restored.percent());
                    known.setInStep(false);
                    known.setSkippedPlace(null);
                    // Someone who hadn't read here before has nothing to send, also when the book was opened.
                    known.setOverwriteMoon(!places.isAtStart(restored));
                });
                forgetOnlyOpened();
                return history.add(link.bookFileId(), entry(MoonSyncResult.UNDONE).grimmoryPosition(now.position()).grimmoryPercent(now.percent())
                        .bookPercent(shownNow).incomingPosition(restored.position())
                        .incomingPercent(undone.getBookPercent() == null ? restored.percent() : undone.getBookPercent()).build());
            });
        }

        private void seen(MoonSyncStateEntity known) {
            known.setMoonModifiedAt(toMillis(file.modifiedAt()));
            known.setMoonMd5(file.md5());
        }

        private List<String> placesSent() {
            return history.placesSentToMoon(link);
        }

        /** In a dry run only for the rest of this sync: {@link #state} was read outside a transaction, so nobody stores it. */
        private void changeState(Consumer<MoonSyncStateEntity> change) {
            if (dryRun) {
                change.accept(state);
            } else {
                transactionTemplate.executeWithoutResult(_ -> stateRepository.findById(link.matchId()).ifPresent(stored -> {
                    change.accept(stored);
                    state = stored;
                }));
                questions.invalidate(link.matchId());
            }
        }

        /**
         * Moon+ has nothing new, but its last position may have been taken over without its exact place: exact positions
         * were off, or the place got lost since. Not when Grimmory's own position was kept.
         */
        private Optional<MoonSyncHistoryEntry> addMissingPosition() {
            if (!exact || !state.isInStep() || state.isPositionUnresolvable() || !lacksPosition(grimmoryPlace()) || isOnDevice()) {
                return Optional.empty();
            }
            MoonPlace moon = convert(last);
            if (moon.place() == null) {
                if (book != null) {
                    changeState(known -> known.setPositionUnresolvable(true));
                }
                return Optional.empty();
            }
            return decideAndCommit(moon, grimmory -> lacksPosition(grimmory) ? MoonSyncResult.APPLIED : null);
        }

        /** A place from a Kobo or KOReader lacks a position to go by, and its percentage can still be the same as before. */
        private boolean isOnDevice() {
            return progressRepository.findByUserIdAndBookFileId(link.userId(), link.bookFileId())
                    .filter(progress -> progress.getPositionData() == null ? progress.getPositionHref() != null
                            : EpubCfi.isFromKoreader(progress.getPositionData())).isPresent();
        }

        private boolean lacksPosition(GrimmoryPlace grimmory) {
            return grimmory.exists() && grimmory.position() == null && !hasChanged(grimmory);
        }

        private MoonPlace convert(MoonPosition position) {
            loadBook();
            Optional<InReader> place = Optional.empty();
            try {
                place = book == null ? place : book.toReader(position);
            } catch (RuntimeException e) {
                log.warn("Moon+ sync: can't find Moon+'s position in book file {}, taking its percentage: {}", link.bookFileId(), e.toString());
            }
            return MoonPlace.of(position, place.orElse(null), book);
        }

        private void loadBook() {
            if (book != null) {
                return;
            }
            // First what comes from Drive: if that fails, the sync is to be tried again. Pages needn't be compared by characters.
            List<MoonAnnotationRecord> records = withMoon && !link.isPdf() ? readNotes() : List.of();
            readBook(records).ifPresent(read -> {
                book = read;
                places = new PlaceComparison(read);
            });
        }

        /** Enough to compare Grimmory's places, without Moon+'s folder. */
        private void loadPlaces() {
            places = readBook(List.of()).map(PlaceComparison::new).orElse(places);
        }

        private Optional<BookPlaces> readBook(List<MoonAnnotationRecord> records) {
            try {
                return Optional.of(link.places(records));
            } catch (RuntimeException e) {
                log.warn("Moon+ sync: can't read book file {}, so no exact places in it are known: {}", link.bookFileId(), e.toString());
                return Optional.empty();
            }
        }

        /** Moon+'s highlights show how it counts characters. */
        private List<MoonAnnotationRecord> readNotes() {
            try {
                return store().read(MoonFile.notesName(link.moonFileName()))
                        .map(content -> phoneHighlights.among(MoonAnnotationFile.parse(content).records(), DigestUtils.md5DigestAsHex(content), link)).orElse(List.of());
            } catch (MoonFormatException e) {
                log.debug("Moon+ sync: can't read the highlights of '{}'", link.moonFileName(), e);
                return List.of();
            }
        }

        private MoonSyncResult decide(MoonPlace moon, GrimmoryPlace grimmory) {
            Optional<MoonSyncResult> same = ifSamePlace(moon, grimmory);
            if (same.isPresent()) {
                return same.get();
            }
            if (isOurs(grimmory)) {
                return MoonSyncResult.GRIMMORY_NEWER;
            }
            // Before the check for an old place: Moon+ was at the start of any book once, and an old place can be written over.
            // So was one that couldn't know Grimmory's place, and someone may have leafed on from there.
            boolean isUnaware = isUnaware();
            boolean isFirstAndApart = isFirst(isUnaware) && isApart(moon, grimmory);
            boolean isBehind = isAtStart(moon) && (isFurther(grimmory, moon, NEAR) || isFirstAndApart) || isUnaware && isFurther(grimmory, moon, WORTH_ASKING);
            if (isBehind && !isGrimmoryNewer(moon, grimmory)) {
                return MoonSyncResult.BACKWARDS;
            }
            if (isFirstAndApart && !isAtStart(moon)) {
                return MoonSyncResult.APART;
            }
            if (state != null && !isLastPlace(moon.position()) && !finishesFromNearby(moon, grimmory)
                    && wasThereBefore(moon.position())) {
                return MoonSyncResult.STALE;
            }
            return isGrimmoryNewer(moon, grimmory) ? MoonSyncResult.GRIMMORY_NEWER : MoonSyncResult.APPLIED;
        }

        private Optional<MoonSyncResult> ifSamePlace(MoonPlace moon, GrimmoryPlace grimmory) {
            if (isPageFromReadsync(grimmory, moon)) {
                return Optional.of(MoonSyncResult.APPLIED);
            }
            if (!isSamePlace(grimmory, moon)) {
                return Optional.empty();
            }
            boolean givesPosition = exact && moon.place() != null && grimmory.position() == null;
            return Optional.of(givesPosition || finishes(moon, grimmory) ? MoonSyncResult.APPLIED : MoonSyncResult.ALREADY_THERE);
        }

        /** Nobody read the place that a reader opened too early saves: what counts is the one it was saved over. */
        private GrimmoryPlace reached(GrimmoryPlace grimmory) {
            return isFromBeforePull(grimmory) ? GrimmoryPlace.of(state) : grimmory;
        }

        private boolean isGrimmoryNewer(MoonPlace moon, GrimmoryPlace grimmory) {
            GrimmoryPlace reached = reached(grimmory);
            if (reached.readAt() == null) {
                return false;
            }
            // Where Moon+ opens a book that it doesn't know. But an open question is for someone to answer.
            boolean isAsked = state != null && state.getSkippedPlace() != null;
            if (isAtStart(moon) && !places.isAtStart(reached) && isUnaware() && !isAsked) {
                return true;
            }
            // Never synced and at the start: that is where the reader opens a book, later than anything that was read in Moon+.
            boolean competing = state == null ? !places.isAtStart(reached)
                    : hasChanged(reached) || mayHaveReadOn(reached) && places.percentBehind(moon, reached) > 0;
            // The database keeps Grimmory's in seconds.
            return competing && !reached.readAt().isBefore(file.modifiedAt().truncatedTo(ChronoUnit.SECONDS));
        }

        /** Whether a file that nothing is known of has only what Grimmory once wrote there itself, and Grimmory has a place in the book. */
        private boolean isOurs(GrimmoryPlace grimmory) {
            return state == null && grimmory.exists() && !places.isAtStart(grimmory) && madeFiles.isAsMade(link, file);
        }

        /**
         * Whether each side has come to its place without knowing the other's, and nobody has chosen between them since. Not after Grimmory's went to Moon+: then the
         * phone has asked, or could have.
         */
        private boolean isFirst(boolean isUnaware) {
            return state == null || isUnaware && !state.isInStep();
        }

        /**
         * Whether Moon+ may have opened the book without knowing Grimmory's place, and hasn't got it since, or nobody has answered yet which place of a first sync to keep:
         * {@link MoonBookMatchEntity#isPlaceUnknown}.
         */
        private boolean isUnaware() {
            return matchRepository.findById(link.matchId()).filter(MoonBookMatchEntity::isPlaceUnknown).isPresent();
        }

        private static boolean isAtStart(MoonPlace moon) {
            return moon.percent() <= START_OF_BOOK || moon.isFirstPageOfPdf();
        }

        /**
         * Whether Grimmory is further into the book than Moon+, be it in another file of it.
         *
         * @param margin by more than this, in percentage points
         */
        private boolean isFurther(GrimmoryPlace grimmory, MoonPlace moon, double margin) {
            GrimmoryPlace reached = reached(grimmory);
            Float inOtherFile = percentInOtherFile(file.modifiedAt());
            return reached.exists() && places.percentBehind(moon, reached) > margin && places.percentBehind(moon, grimmory) > margin
                    || inOtherFile != null && inOtherFile - moon.percent() > margin;
        }

        /** Whether someone has read the file here, and is well away from Moon+, whichever is further on. */
        private boolean isApart(MoonPlace moon, GrimmoryPlace grimmory) {
            GrimmoryPlace reached = reached(grimmory);
            return reached.exists() && !places.isAtStart(reached) && Math.abs(places.percentBehind(moon, reached)) > WORTH_ASKING;
        }

        /**
         * How far another file of the book was read, if it was the one read last until a given time: that is what the book's
         * page shows, until this file is said to be read then.
         */
        private @Nullable Float percentInOtherFile(Instant until) {
            return progressRepository.findByUserIdAndBookFileBookIdIn(link.userId(), List.of(link.bookId())).stream()
                    .filter(progress -> progress.getProgressPercent() != null && progress.getLastReadTime() != null)
                    .max(Comparator.comparing(UserBookFileProgressEntity::getLastReadTime))
                    .filter(progress -> progress.getBookFile().getId() != link.bookFileId() && !progress.getLastReadTime().isAfter(until))
                    .map(UserBookFileProgressEntity::getProgressPercent).orElse(null);
        }

        private boolean wasThereBefore(MoonPosition position) {
            return history.hasSeen(link, MoonPlace.keyOf(position))
                    || placesSent().stream().anyMatch(place -> MoonPlace.isNearby(place, position));
        }

        private static boolean finishes(MoonPlace moon, GrimmoryPlace grimmory) {
            return moon.percent() == 100 && (!grimmory.exists() || !PlaceComparison.isSamePercent(grimmory.percent(), 100));
        }

        /** Who pages back on the last pages comes to the end again, and can't read on from there. */
        private boolean finishesFromNearby(MoonPlace moon, GrimmoryPlace grimmory) {
            return grimmory.exists() && finishes(moon, grimmory) && places.percentBehind(moon, grimmory) >= -NEAR;
        }

        /** When the place was read. Moon+ writes it again without anyone reading on, and a place can only lack its position. */
        private Instant readAt(MoonPlace moon, GrimmoryPlace grimmory) {
            boolean isSame = isSamePlace(grimmory, moon) || isPageFromReadsync(grimmory, moon);
            boolean readOn = state != null && isSkipped(moon.position()) || finishes(moon, grimmory) || !isLastPlace(moon.position()) && !isSame;
            return readOn || grimmory.readAt() == null ? file.modifiedAt() : grimmory.readAt();
        }

        /**
         * readsync gave Grimmory the number of a PDF's page as Moon+ counts it, from 0, so that Grimmory is a page too early. It came with
         * Moon+'s percentage of the right page; Grimmory's reader would have saved that of its own. In a PDF of more than about 650 pages
         * the two can be the same.
         */
        private boolean isPageFromReadsync(GrimmoryPlace grimmory, MoonPlace moon) {
            return state == null && link.isPdf() && moon.key().equals(grimmory.position())
                    && places.hasPercentOfMoon(grimmory, moon.position().percent());
        }

        private boolean isSamePlace(GrimmoryPlace grimmory, MoonPlace moon) {
            // Before the first sync it can be readsync's: the percentage Moon+ gives itself, which lags behind its place.
            boolean fromReadsync = state == null && grimmory.exists() && (moon.place() == null || places.definite(grimmory).position() == null)
                    && PlaceComparison.isSamePercent(grimmory.percent(), moon.position().percent());
            return fromReadsync || places.isSamePlace(grimmory, moon);
        }

        /** Whether Grimmory is somewhere else than when both sides were last compared. Opening the book there isn't a change. */
        private boolean hasChanged(GrimmoryPlace grimmory) {
            return places.isElsewhere(grimmory, GrimmoryPlace.of(state));
        }

        /** {@link #hasChanged} can't tell opening the book at a percentage from reading on by about a page. */
        private boolean mayHaveReadOn(GrimmoryPlace grimmory) {
            return places.definite(grimmory).position() != null && places.definite(GrimmoryPlace.of(state)).position() == null;
        }

        private GrimmoryPlace grimmoryPlace() {
            return grimmoryPlaces.in(link);
        }

        /**
         * Decides outside a transaction, as looking up places reads the book, and again if someone read on in Grimmory
         * in the meantime.
         *
         * @param decision null for nothing to do
         */
        private Optional<MoonSyncHistoryEntry> decideAndCommit(MoonPlace moon, Function<GrimmoryPlace, @Nullable MoonSyncResult> decision) {
            for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                GrimmoryPlace grimmory = grimmoryPlace();
                MoonSyncResult result = decision.apply(grimmory);
                if (result == null) {
                    return Optional.empty();
                }
                Instant readAt = readAt(moon, grimmory);
                Outcome commit = transactionTemplate.execute(_ -> commit(moon, grimmory, result, readAt));
                if (commit.done()) {
                    return commit.entry();
                }
            }
            log.debug("Moon+ sync: left the position of '{}' to the next pull, as Grimmory's keeps changing", link.moonFileName());
            return Optional.empty();
        }

        private Outcome commit(MoonPlace moon, GrimmoryPlace grimmory, MoonSyncResult result, Instant readAt) {
            if (!isStillLinked()) {
                return Outcome.NOTHING_TO_DO;
            }
            if (!grimmoryPlace().equals(grimmory)) {
                return Outcome.OUTDATED;
            }
            InReader written = exact ? moon.place() : null;
            GrimmoryPlace incoming = new GrimmoryPlace(written == null ? null : written.position(), (float) moon.percent(), null);
            MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry = entry(result).bookPercent(percentInOtherFile(readAt));
            if (!dryRun && result == MoonSyncResult.APPLIED) {
                entry.statusBefore(bookProgressRepository.findByUserIdAndBookId(link.userId(), link.bookId()).map(UserBookProgressEntity::getReadStatus).orElse(null));
                write(incoming, written == null ? null : written.href(), readAt);
                entry.readAt(grimmoryPlace().readAt()).readBefore(grimmory.readAt());
            }
            saveState(moon, result, grimmory, incoming);
            if (result == MoonSyncResult.KEPT) {
                forgetOnlyOpened();
            }
            return Outcome.done(history.add(link.bookFileId(), entry
                    .note(result == MoonSyncResult.APPLIED ? note(moon) : null).moonPlace(moon.key())
                    .grimmoryPosition(grimmory.position()).grimmoryPercent(grimmory.percent())
                    .incomingPosition(incoming.position()).incomingPercent(incoming.percent()).build()));
        }

        private boolean isStillLinked() {
            return matchRepository.findById(link.matchId()).filter(match -> match.getMoonFileName().equals(link.moonFileName())).isPresent();
        }

        private @Nullable MoonSyncNote note(MoonPlace moon) {
            if (!exact) {
                return null;
            }
            if (moon.place() == null) {
                return MoonSyncNote.PERCENT_ONLY;
            }
            return moon.place().exact() ? null : MoonSyncNote.INEXACT;
        }

        /** Also to KOReader and Hardcover, as any progress. Without a position the reader opens the book at the percentage. */
        private void write(GrimmoryPlace place, @Nullable String href, Instant readAt) {
            BookFileProgress progress = new BookFileProgress(link.bookFileId(), place.position(), href, place.percent(), null, null);
            readingProgressService.updateFileProgress(link.userId(), link.bookId(), progress, readAt);
        }

        private void saveState(MoonPlace moon, MoonSyncResult result, GrimmoryPlace grimmory, GrimmoryPlace incoming) {
            if (result == MoonSyncResult.STALE) {
                // Someone who read on here since has nothing to decide. Opening the file isn't that, however late it was.
                boolean decided = !onlyOpened && isGrimmoryNewer(moon, grimmory);
                changeState(known -> {
                    seen(known);
                    known.setOverwriteMoon(known.isOverwriteMoon() || decided);
                    known.setSkippedPlace(decided ? null : moon.key());
                });
                return;
            }
            boolean isFirst = state == null;
            MoonSyncStateEntity known = newState(file, moon.position(), result == MoonSyncResult.APPLIED ? incoming : grimmory);
            // A book that can't be read just now may be later.
            known.setPositionUnresolvable(moon.place() == null && book != null);
            known.setInStep(result == MoonSyncResult.APPLIED || result == MoonSyncResult.ALREADY_THERE);
            known.setOverwriteMoon(result == MoonSyncResult.GRIMMORY_NEWER || result == MoonSyncResult.KEPT);
            known.setSkippedPlace(result.isLeftAlone() ? moon.key() : null);
            replaceState(known);
            // Moon+ opens a book at its start that it doesn't know, so that is its place in a first sync, too.
            boolean isLeftThere = result == MoonSyncResult.BACKWARDS || result == MoonSyncResult.GRIMMORY_NEWER;
            if (!dryRun && (result == MoonSyncResult.APART || isLeftThere && isFirst && isApart(moon, grimmory))) {
                // Until someone has chosen, or Moon+ has got Grimmory's, wherever Moon+ goes from there.
                matchRepository.setPlaceUnknown(link.matchId(), link.moonFileName(), true);
            }
            // Nor will Moon+ ever get to know one that isn't sent. Someone has chosen, and what is read there from now on is news again.
            if (known.isInStep() || result == MoonSyncResult.KEPT && !isSent(link.type(), settings)) {
                markPlaceKnown();
            }
        }

        private void markPlaceKnown() {
            if (!dryRun) {
                matchRepository.setPlaceUnknown(link.matchId(), link.moonFileName(), false);
            }
        }

        private MoonSyncStateEntity newState(MoonFile seen, MoonPosition position, GrimmoryPlace grimmory) {
            MoonSyncStateEntity known = new MoonSyncStateEntity();
            known.setMatchId(link.matchId());
            known.setMoonModifiedAt(toMillis(seen.modifiedAt()));
            known.setMoonMd5(seen.md5());
            known.setMoonPosition(position.serialize());
            known.setGrimmoryPosition(grimmory.position());
            known.setGrimmoryPercent(grimmory.percent());
            return known;
        }

        /** In a dry run only for the rest of this sync. */
        private void replaceState(MoonSyncStateEntity known) {
            know(dryRun ? known : stateRepository.save(known));
            if (!dryRun) {
                questions.invalidate(link.matchId());
            }
        }

        // ---- To Moon+ ----

        /**
         * Sends Grimmory's position if someone has read on in Grimmory, or if it is to replace Moon+'s anyway. Never a
         * percentage alone: Moon+'s old place would stay in the file and send the phone back there.
         */
        Outcome push() {
            boolean decided = file != null ? state != null && isLastSeen(file) : getsFile();
            GrimmoryPlace grimmory = grimmoryPlace();
            if (!decided || isUpForDecision() || !isNews(grimmory)) {
                return Outcome.NOTHING_TO_DO;
            }
            loadBook();
            if (isFromBeforePull(grimmory)) {
                return skip(MoonSyncResult.STALE, grimmory);
            }
            InMoon place = book == null || grimmory.position() == null ? null : book.toMoon(grimmory.position(), last).orElse(null);
            if (place == null) {
                findings.onlyPercentKnown = grimmory.position() == null;
                return skip(MoonSyncResult.UNRESOLVABLE, grimmory);
            }
            String device = device().orElse(null);
            if (device == null) {
                return skip(MoonSyncResult.NO_DEVICE_ID, grimmory);
            }
            return send(MoonPlace.positionAt(place.key(), device, book.percentInMoon(grimmory)), place.exact(), grimmory);
        }

        /**
         * Whether a book without a position in Moon+'s folder gets one: a book that Moon+ doesn't know yet, if that is on and needn't wait for its download, or one that
         * the phone has by its notes, unless Grimmory made their file. A position that was synced before was deleted by someone, and only comes back with notes.
         */
        private boolean getsFile() {
            boolean startedHere = state == null && canStart(link.type(), settings)
                    && !downloads.isAwaited(link.userId(), link.bookFileId(), link.moonFileName(), settings);
            return startedHere || store().find(MoonFile.notesName(link.moonFileName())).filter(notes -> !madeFiles.isAsMade(link, notes)).isPresent();
        }

        /** While the book's page asks which side to keep, nothing is written over. It can't ask what the history has forgotten. */
        private boolean isUpForDecision() {
            return state != null && state.getSkippedPlace() != null && (dryRun || history.lastSkipped(link, state.getSkippedPlace()).isPresent());
        }

        private boolean isNews(GrimmoryPlace grimmory) {
            if (!grimmory.exists()) {
                return false;
            }
            if (state != null && state.isOverwriteMoon()) {
                return true;
            }
            if (state == null || state.getGrimmoryPercent() == null) {
                // The reader opens a book there that nobody read yet.
                loadBook();
                return !places.isAtStart(grimmory);
            }
            if (grimmory.isExactly(GrimmoryPlace.of(state))) {
                return false;
            }
            loadBook();
            return hasChanged(grimmory);
        }

        /** {@link #hasReadOnSince}, which is remembered for {@link #syncUnasked}. */
        boolean noteWhetherReadOn(BookReadEvent firstRead) {
            boolean readOn = hasReadOnSince(firstRead);
            if (readOn) {
                rememberOpenedAt(GrimmoryPlace.NONE, false);
            } else {
                rememberOnlyOpened(firstRead);
            }
            return readOn;
        }

        /** Whether Grimmory's position is still to be sent, as {@link #push} decides it, as far as that can be said without Moon+'s folder. */
        boolean isUnsent() {
            GrimmoryPlace grimmory = grimmoryPlace();
            loadBook();
            return grimmory.position() != null && !isUpForDecision() && isNews(grimmory) && !isFromBeforePull(grimmory);
        }

        /**
         * Whether someone went on in Grimmory from where it was before, and didn't only open the book: in the reader that is
         * where another file of the book was, if that was read last. Can store the place that was opened, see
         * {@link #rememberOpened}.
         */
        boolean hasReadOnSince(BookReadEvent firstRead) {
            GrimmoryPlace before = GrimmoryPlace.of(firstRead.before());
            GrimmoryPlace shared = GrimmoryPlace.of(firstRead.sharedBefore());
            GrimmoryPlace opened = GrimmoryPlace.of(firstRead.saved());
            GrimmoryPlace grimmory = grimmoryPlace();
            return grimmory.exists() && hasReadOnFrom(before, opened, grimmory)
                    && (!shared.exists() || shared.equals(before) || hasReadOnFrom(shared, opened, grimmory));
        }

        boolean isOpenedUnsent() {
            return matchRepository.findById(link.matchId()).filter(MoonBookMatchEntity::isOpenedUnsent).isPresent();
        }

        /** Whether Grimmory is where the file was last opened without anyone reading on. */
        boolean wasOnlyOpened(GrimmoryPlace grimmory) {
            return grimmory.exists() && matchRepository.findById(link.matchId()).map(GrimmoryPlace::opened)
                    .filter(opened -> opened.exists() && Objects.equals(opened.position(), grimmory.position())
                            && (opened.position() != null || PlaceComparison.isSamePercent(opened.percent(), grimmory.percent()))).isPresent();
        }

        /** For {@link #syncUnasked}. When the place was read before and is still to be sent, opening the book there doesn't change that. */
        private void rememberOnlyOpened(BookReadEvent firstRead) {
            GrimmoryPlace before = GrimmoryPlace.of(firstRead.before());
            GrimmoryPlace grimmory = grimmoryPlace();
            if (grimmory.exists()) {
                boolean wasToBeSent = before.position() != null && isNews(before) && (!wasOnlyOpened(before) || isOpenedUnsent());
                // Otherwise it was opened where another file of the book was read.
                boolean there = wasToBeSent && !places.isElsewhere(grimmory, before);
                rememberOpenedAt(grimmory, there);
            }
        }

        /** Someone chose Grimmory's position, so it is to be sent however it got there. */
        private void forgetOnlyOpened() {
            if (!dryRun) {
                rememberOpenedAt(GrimmoryPlace.NONE, false);
            }
        }

        private void rememberOpenedAt(GrimmoryPlace opened, boolean unsent) {
            transactionTemplate.executeWithoutResult(_ ->
                    matchRepository.setOpened(link.matchId(), link.moonFileName(), opened.position(), opened.percent(), unsent));
        }

        private boolean hasReadOnFrom(GrimmoryPlace before, GrimmoryPlace opened, GrimmoryPlace grimmory) {
            if (grimmory.position() != null && grimmory.position().equals(before.position())) {
                return false;
            }
            loadBook();
            if (places.definite(before).position() == null && opened.position() != null) {
                // Wherever the reader went for that: to a page near the percentage, or the start of the book or a chapter.
                rememberOpened(opened);
                return places.isElsewhere(grimmory, opened);
            }
            return before.exists() ? places.isElsewhere(grimmory, before) : !places.isAtStart(grimmory);
        }

        /**
         * Until now only a percentage was known of the place both sides were compared at. The page the reader opened for it is
         * that place, and leaving that page is reading on, which can't be told from the percentage.
         */
        private void rememberOpened(GrimmoryPlace opened) {
            if (state != null && state.getGrimmoryPercent() != null && places.definite(GrimmoryPlace.of(state)).position() == null && !hasChanged(opened)) {
                changeState(known -> {
                    known.setGrimmoryPosition(opened.position());
                    known.setGrimmoryPercent(opened.percent());
                });
            }
        }

        /**
         * Whether Grimmory is back where it was before it took over Moon+'s position, be it a few times ago: a reader that was
         * opened before that still shows its old place and saves it. Turning a page there does count as reading on. Without a
         * position only the place before the last time counts: the reader saves one when it opens, so it was opened just then. The same
         * goes for the place of another file of the book, if that was the one read last then: the reader opens an e-book there.
         */
        private boolean isFromBeforePull(GrimmoryPlace grimmory) {
            if (!grimmory.exists() || state == null || !state.isInStep()) {
                return false;
            }
            List<MoonSyncHistoryEntity> takenOver = history.takenOverSinceLastSent(link);
            if (!link.isPdf() && !takenOver.isEmpty() && takenOver.getFirst().getBookPercent() != null
                    && isBackAt(new GrimmoryPlace(null, takenOver.getFirst().getBookPercent(), null), grimmory)) {
                return true;
            }
            List<GrimmoryPlace> before = takenOver.stream().map(GrimmoryPlace::before).toList();
            return IntStream.range(0, before.size()).filter(i -> i == 0 || places.definite(before.get(i)).position() != null)
                    .anyMatch(i -> isBackAt(before.get(i), grimmory));
        }

        private boolean isBackAt(GrimmoryPlace before, GrimmoryPlace grimmory) {
            if (!before.exists()) {
                return places.isAtStart(grimmory);
            }
            boolean nearer = Math.abs(grimmory.percent() - before.percent()) < Math.abs(grimmory.percent() - state.getGrimmoryPercent());
            return nearer && !places.isElsewhere(grimmory, before);
        }

        private Optional<String> device() {
            return switch (settings.getProgress().getDeviceId()) {
                // Made on first use, which a dry run isn't.
                case GRIMMORY -> Optional.of(dryRun ? "0" : deviceId.own());
                case BORROWED -> deviceId.borrowed(store(), last);
            };
        }

        private Outcome send(MoonPosition position, boolean exactly, GrimmoryPlace grimmory) {
            MoonSyncHistoryEntity sent = toMoonEntry(MoonSyncResult.APPLIED, grimmory).note(exactly ? null : MoonSyncNote.INEXACT)
                    .moonPlace(MoonPlace.keyOf(position)).incomingPercent((float) position.percent()).build();
            if (dryRun) {
                return Outcome.done(history.add(link.bookFileId(), sent));
            }
            if (!isStillLinked()) {
                return Outcome.NOTHING_TO_DO;
            }
            byte[] content = position.serialize().getBytes(StandardCharsets.UTF_8);
            MoonFile written = (file == null ? madeFiles.make(link, store(), MoonFile.positionName(link.moonFileName()), content)
                    : madeFiles.replace(link, store(), file, content)).orElse(null);
            if (written == null) {
                return Outcome.OUTDATED;
            }
            return Outcome.done(transactionTemplate.execute(_ -> {
                if (isStillLinked()) {
                    MoonSyncStateEntity known = newState(written, position, grimmory);
                    known.setInStep(true);
                    replaceState(known);
                    markPlaceKnown();
                }
                return history.add(link.bookFileId(), sent);
            }));
        }

        private Outcome skip(MoonSyncResult result, GrimmoryPlace grimmory) {
            return Outcome.done(history.add(link.bookFileId(), toMoonEntry(result, grimmory).build()));
        }

        private MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder toMoonEntry(MoonSyncResult result, GrimmoryPlace grimmory) {
            return MoonProgressService.entry(link, settings, MoonSyncDirection.TO_MOON, result)
                    .grimmoryPosition(grimmory.position()).grimmoryPercent(grimmory.percent());
        }
    }
}
