package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.moonsync.MoonInspection;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncAllRun;
import org.booklore.model.dto.moonsync.MoonSyncChoices;
import org.booklore.model.dto.moonsync.MoonSyncFailure;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.dto.moonsync.MoonSyncSettingsResponse;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.dto.moonsync.MoonSyncWarnings;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.UserRepository;
import org.booklore.service.NotificationService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.moonsync.MoonBookLinkService.SyncedFile;
import org.booklore.service.moonsync.MoonRenaming.Renamed;
import org.booklore.service.moonsync.MoonProgressService.ReaderOpened;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Moon+ Reader sync, as the rest of Grimmory sees it. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonSyncService {

    /** What the browser's address bar shows for a folder, or "Copy link" gives. */
    private static final Pattern FOLDER_LINK = Pattern.compile("https://drive\\.google\\.com/(?:.*/folders/|.*[?&]id=)([^/?&#]+).*");
    private static final Pattern FOLDER_ID = Pattern.compile("[A-Za-z0-9_-]+");

    private static final Duration LONGEST_SYNC_BEFORE_DOWNLOAD = Duration.ofSeconds(10);

    private final AppSettingService appSettingService;
    private final AppProperties appProperties;
    private final UserRepository userRepository;
    private final AuthenticationService authenticationService;
    private final MoonStoreFactory storeFactory;
    private final MoonBookLinkService linkService;
    private final MoonProgressService progressService;
    private final MoonHighlightService highlightService;
    private final MoonPdfHighlightService pdfHighlightService;
    private final MoonRenaming renaming;
    private final DeletedHighlights deletedHighlights;
    private final MoonSyncHistory history;
    private final MoonWarningService warningService;
    private final MoonSyncAll syncAll;
    private final MoonInspector inspector;
    private final NotificationService notificationService;

    public MoonSyncSettingsResponse settings() {
        return settings(null);
    }

    private MoonSyncSettingsResponse settings(@Nullable Integer booksToConfirm) {
        return new MoonSyncSettingsResponse(currentSettings(), trimToNull(appProperties.getMoonSync().getServiceAccountFile()), booksToConfirm);
    }

    /**
     * Stores the settings. When that turns Moon+ sync on, or points it elsewhere, Moon+'s books are linked in the
     * background; {@link #links()} says whether that is still going on, and what is wrong if the folder can't be read. Each
     * linked book is synced then, too, as well as when progress, highlights, making their files or deleting them are what is turned on.
     * Turning Dry run off ends a sync of all books that is under way.
     *
     * @param askBeforeSending stores nothing when that makes Grimmory sync each linked book by itself, or send more while it does, and that can write to
     *                         Moon+, but says how many there are
     */
    public synchronized MoonSyncSettingsResponse saveSettings(MoonSyncSettings settings, boolean askBeforeSending) {
        MoonSyncSettings before = currentSettings();
        normalize(settings.getConnection());
        validate(settings.getConnection(), before.getConnection());
        boolean connectedElsewhere = !settings.getConnection().equals(before.getConnection());
        Set<MoonSyncPart> parts = MoonSyncPart.on(settings);
        Set<MoonSyncPart> partsBefore = MoonSyncPart.on(before);
        boolean syncsAll = !partsBefore.containsAll(parts) || connectedElsewhere && !parts.isEmpty();
        if (askBeforeSending && (syncsAll || sendsMoreUnasked(before, settings)) && MoonSyncPart.writesToMoon(settings)) {
            return settings(linkService.syncedBooks(settings).size());
        }
        Runnable store = () -> appSettingService.updateSetting(AppSettingKey.MOON_SYNC_SETTINGS, settings);
        if (before.getRunning().isDryRun() && !settings.getRunning().isDryRun()) {
            syncAll.stopAndStore(store);
        } else {
            store.run();
        }
        if (connectedElsewhere) {
            linkService.linkNewBooksInBackground(settings);
        }
        if (syncsAll) {
            syncAll.start();
        }
        if (connectedElsewhere || !parts.equals(partsBefore)) {
            // Their open pages can show warnings that don't count any more.
            Stream.of(before, settings).map(each -> each.getConnection().getLinkedUserId()).filter(Objects::nonNull).distinct().forEach(warningService::tell);
        }
        return settings();
    }

    /**
     * Whether the background sync is turned on, or it, or a sync of all books that is under way, comes across something that is sent from now on: a format, or
     * the first position of a linked book, which can have waited for its download until now.
     */
    private boolean sendsMoreUnasked(MoonSyncSettings before, MoonSyncSettings settings) {
        boolean sweeps = settings.getRunning().isSweepEnabled();
        Set<BookFileType> formats = MoonSyncPart.sentFormats(settings);
        boolean sendsMore = !MoonSyncPart.sentFormats(before).containsAll(formats)
                || !formats.isEmpty() && settings.getProgress().isStartInMoon() && (!before.getProgress().isStartInMoon()
                || MoonDownloads.startsOnDownloadOnly(before) && !MoonDownloads.startsOnDownloadOnly(settings));
        return sweeps && !before.getRunning().isSweepEnabled() || (sweeps || syncAll.last().running()) && sendsMore;
    }

    /** Links Moon+'s new books and syncs every linked one, in the background. Not while that is going on already, or sync is off. */
    public MoonSyncAllRun syncAll() {
        return syncAll.start();
    }

    /** How far {@link #syncAll} is, or how it ended the last time, whoever or whatever started it. */
    public MoonSyncAllRun syncAllRun() {
        return syncAll.last();
    }

    /** Tries a connection that needn't be saved yet. */
    public MoonConnectionTestResult testConnection(MoonSyncSettings.Connection connection) {
        normalize(connection);
        MoonConnection tested = MoonBookLinkService.connection(connection);
        String account = null;
        try {
            account = storeFactory.account(tested);
            return new MoonConnectionTestResult(account, storeFactory.inspect(tested), null);
        } catch (MoonStoreException e) {
            log.info("Moon+ sync: the connection test failed ({}): {}", e.getProblem(), e.getMessage());
            return new MoonConnectionTestResult(account, null, e.getProblem());
        }
    }

    public MoonLinkOverview links() {
        return linkService.overview(currentSettings());
    }

    /** The links of one book, as far as they concern whoever asks. */
    public List<MoonBookLink> linksOf(long bookId) {
        return linkService.linksOf(bookId, authenticationService.getAuthenticatedUser(), currentSettings());
    }

    /**
     * Takes over what is new in Moon+ for the files of a book, as the linked user, whoever asks. Does nothing for anyone
     * but that user and admins. Grimmory's position isn't sent, as opening a book saves one, too, but its highlights are. Links files that
     * aren't yet when Moon+ has them by now, and gives those that Moon+ has downloaded under another name since that name.
     *
     * @return what was done or decided; empty when there is nothing new
     */
    public List<MoonSyncHistoryEntry> pull(long bookId) {
        return linkAndSync(bookId, (link, settings) -> highlightService.syncAfter(progressService.pull(link, settings), link, settings));
    }

    /**
     * {@link #pull}, but also sends Grimmory's position to Moon+ where that is the news.
     *
     * @return what was done or decided; empty when neither side has anything new
     */
    public List<MoonSyncHistoryEntry> sync(long bookId) {
        return linkAndSync(bookId, (link, settings) -> highlightService.syncAfter(progressService.sync(link, settings), link, settings));
    }

    private List<MoonSyncHistoryEntry> linkAndSync(long bookId, BiFunction<MoonLinkedFile, MoonSyncSettings, List<MoonSyncHistoryEntry>> step) {
        MoonSyncSettings settings = currentSettings();
        List<MoonSyncHistoryEntry> renamed = List.of();
        if (MoonBookLinkService.concerns(authenticationService.getAuthenticatedUser(), settings)) {
            linkService.linkIfFound(bookId, settings);
            renamed = renaming.toNamesOnPhone(bookId, _ -> true, settings, link -> step.apply(link, settings)).entries();
        }
        return tellingOfFailure(Stream.concat(renamed.stream(), forEachFile(bookId, step).stream()).toList());
    }

    /**
     * What is wrong with sync right now, for the linked user and admins; nothing for anyone else. Not about books that aren't
     * synced any more, by the settings or because the linked user can't open them.
     */
    public MoonSyncWarnings warnings() {
        MoonSyncSettings settings = currentSettings();
        if (!MoonBookLinkService.isActive(settings) || !MoonBookLinkService.concerns(authenticationService.getAuthenticatedUser(), settings)) {
            return MoonSyncWarnings.NONE;
        }
        Map<Boolean, List<MoonSyncWarning>> byGeneral = warningService.open(settings.getConnection().getLinkedUserId()).stream()
                .collect(Collectors.partitioningBy(warning -> warning.kind().isGeneral()));
        Map<Long, SyncedFile> syncedFiles = byGeneral.get(false).isEmpty() ? Map.of() : linkService.syncedFiles(settings).stream()
                .collect(Collectors.toMap(SyncedFile::bookFileId, Function.identity()));
        return new MoonSyncWarnings(byGeneral.get(true), byGeneral.get(false).stream()
                .filter(warning -> syncedFiles.containsKey(warning.bookFileId()) && counts(warning.kind(), syncedFiles.get(warning.bookFileId()), settings))
                .toList());
    }

    /** Whether a warning of a kind is about something that is synced for the file. */
    private static boolean counts(MoonWarningKind kind, SyncedFile file, MoonSyncSettings settings) {
        if (kind.isAboutHighlights()) {
            return kind.isAboutSending() ? MoonHighlightService.isSent(file.holdsHighlights(), file.type(), settings) : MoonHighlightService.isSynced(file.holdsHighlights(), settings);
        }
        return kind.isAboutSending() ? MoonProgressService.isSent(file.type(), settings) : MoonProgressService.isSynced(file.type(), settings);
    }

    /** What can be decided about a book's sync; nothing for anyone but the linked user and admins. */
    public MoonSyncChoices choices(long bookId) {
        MoonSyncSettings settings = currentSettings();
        List<MoonSyncChoices> ofFiles = linkService.filesToSync(bookId, authenticationService.getAuthenticatedUser(), settings).stream()
                .map(link -> progressService.choices(link, settings)).toList();
        return new MoonSyncChoices(ofFiles.stream().flatMap(choices -> choices.skipped().stream()).toList(),
                ofFiles.stream().flatMap(choices -> choices.undoable().stream()).toList());
    }

    /**
     * Takes over a position of Moon+'s that was left alone.
     *
     * @param entryId the entry of the history that says so
     * @return what was done or decided; empty when that isn't up for decision any more, or not for whoever asks
     */
    public List<MoonSyncHistoryEntry> useMoon(long bookId, long entryId) {
        return forEachFile(bookId, (link, settings) -> progressService.useMoon(link, settings, entryId));
    }

    /** As {@link #useMoon}, but keeps Grimmory's position, and sends it to Moon+ if its format is sent. */
    public List<MoonSyncHistoryEntry> keepGrimmory(long bookId, long entryId) {
        return forEachFile(bookId, (link, settings) -> progressService.keepGrimmory(link, settings, entryId));
    }

    /**
     * Brings Grimmory back to where it was before it took over Moon+'s position, and sends that to Moon+ if its format is sent.
     *
     * @param entryId the entry of the history that says that it did, which has to be the last one
     * @return what was done; empty when it isn't the last one, was undone, or for whoever may not
     */
    public List<MoonSyncHistoryEntry> undo(long bookId, long entryId) {
        return forEachFile(bookId, (link, settings) -> progressService.undo(link, settings, entryId));
    }

    /** A book's highlights that sync deleted in the last 30 days; none for anyone but the linked user and admins. Also while sync is off. */
    public MoonDeletedHighlights deletedHighlights(long bookId) {
        MoonSyncSettings settings = currentSettings();
        return linkedUserFor(settings).map(userId -> deletedHighlights.recent(userId, bookId, !settings.getRunning().isDryRun())).orElse(MoonDeletedHighlights.NONE);
    }

    /**
     * Brings back a highlight that sync deleted, and syncs the book's highlights, so that Moon+ gets it, too, if they are sent. Links files as {@link #pull}, but
     * renames none: that takes a sync of the position, too.
     *
     * @param deletedId {@link MoonDeletedHighlights.Highlight#id}
     * @return what the sync did or decided
     */
    public List<MoonSyncHistoryEntry> restoreHighlight(long bookId, long deletedId) {
        MoonSyncSettings settings = currentSettings();
        long userId = linkedUserFor(settings).orElseThrow(() -> ApiError.FORBIDDEN.createException("Moon+ sync isn't linked to you"));
        if (settings.getRunning().isDryRun()) {
            throw ApiError.GENERIC_BAD_REQUEST.createException("Nothing is brought back in a dry run");
        }
        deletedHighlights.restore(userId, bookId, deletedId);
        linkService.linkIfFound(bookId, settings);
        renaming.toNamesOnPhone(bookId, _ -> true, settings, null);
        return tellingOfFailure(forEachFile(bookId, highlightService::sync));
    }

    /**
     * Whether Grimmory's reader is to ask Moon+ for its position and highlights in a file. Doesn't look at Moon+'s folder, so it is to ask
     * for one that isn't linked, too, but not to wait for the answer: mostly Moon+ doesn't have the book.
     */
    public MoonReaderSync readerSync(long bookId, long bookFileId) {
        MoonSyncSettings settings = currentSettings();
        Optional<MoonLinkedFile> link = linkedFile(bookId, bookFileId, settings);
        Optional<MoonLinkedFile> toLink = link.isPresent() || !isLinkedUser(settings) ? Optional.empty()
                : linkService.filesToLink(bookId, settings).stream().filter(file -> file.bookFileId() == bookFileId).findFirst();
        Optional<MoonLinkedFile> opened = link.or(() -> toLink);
        return new MoonReaderSync(opened.filter(file -> MoonProgressService.isSynced(file.type(), settings)).isPresent(),
                toLink.isPresent() ? 0 : settings.getRunning().getPullWaitSeconds(),
                opened.filter(file -> MoonHighlightService.isSynced(file, settings)).isPresent());
    }

    /**
     * Syncs the highlights of a file that Grimmory's reader opens, both ways. Apart from {@link #openReader}, which the reader waits
     * for. Links files as {@link #openReader}.
     *
     * @return what was done or decided; empty when neither side has anything new
     */
    public List<MoonSyncHistoryEntry> syncHighlights(long bookId, long bookFileId) {
        MoonSyncSettings settings = currentSettings();
        linkOpened(bookId, bookFileId, settings);
        return linkedFile(bookId, bookFileId, settings).map(link -> {
            List<MoonSyncHistoryEntry> entries = highlightService.sync(link, settings);
            return isToldWithProgress(entries, link, settings) ? entries : tellingOfFailure(entries);
        }).orElse(List.of());
    }

    /** As in {@link #pull}, for a file that Grimmory's reader opens. But no files are renamed: that takes a sync before, and the reader is still to ask about Moon+'s position. */
    private void linkOpened(long bookId, long bookFileId, MoonSyncSettings settings) {
        if (isLinkedUser(settings)) {
            linkService.linkIfFound(bookId, file -> file.getId() == bookFileId, settings);
            renaming.toNamesOnPhone(bookId, file -> file.getId() == bookFileId, settings, null);
        }
    }

    /** When nothing can be read from the folder, syncing the position says so, too: when the book is opened, or was read. */
    private static boolean isToldWithProgress(List<MoonSyncHistoryEntry> entries, MoonLinkedFile link, MoonSyncSettings settings) {
        return MoonProgressService.isSynced(link.type(), settings) && MoonWarningService.folderProblem(entries).isPresent();
    }

    /**
     * Syncs the highlights of a book in which someone made, changed or deleted one, without anyone being logged in, if they are sent to Moon+. Does
     * nothing unless that was the linked user. Links the book when Moon+ has it by now, also when they aren't sent. One that Moon+ doesn't know yet is
     * started there if it has highlights, and their file may be made. One that the phone has under another name gets that, with its place.
     *
     * @param isOnlyDeletion whether all that was done was to delete some, which starts nothing
     */
    void syncAfterHighlighting(long userId, long bookId, boolean isOnlyDeletion) {
        MoonSyncSettings settings = currentSettings();
        if (!isLinked(userId, settings)) {
            return;
        }
        linkService.linkIfFound(bookId, settings);
        if (!isOnlyDeletion) {
            start(bookId, settings, MoonSyncKind.HIGHLIGHTS, file -> linkService.hasHighlightsToStartWith(file, settings));
        }
        List<MoonSyncHistoryEntry> renamed = renaming.toNamesOnPhone(bookId, _ -> true, settings,
                link -> highlightService.syncAfter(progressService.syncUnasked(link, settings), link, settings)).entries();
        usernameOf(userId).ifPresent(username -> tellOfFailure(username, renamed));
        for (MoonLinkedFile link : linkService.filesToSync(bookId, settings)) {
            if (!MoonHighlightService.isSent(link, settings)) {
                continue;
            }
            List<MoonSyncHistoryEntry> entries = highlightService.sync(link, settings);
            if (!isToldWithProgress(entries, link, settings)) {
                usernameOf(userId).ifPresent(username -> tellOfFailure(username, entries));
            }
        }
    }

    /**
     * {@link #pull} for a file that Grimmory's reader is about to open, or has open and looks again. Moon+'s position isn't taken over yet when someone is to
     * choose first, with {@link #jump} or {@link #stay}.
     *
     * @param opening the place that the reader opens, by what it knows, or where it is
     * @return empty when it can open that, or stay there
     */
    public Optional<MoonReaderPlace> openReader(long bookId, long bookFileId, MoonReaderOpening opening) {
        MoonSyncSettings settings = currentSettings();
        linkOpened(bookId, bookFileId, settings);
        return fileInReader(bookId, bookFileId, settings).flatMap(link -> {
            String position = link.isPdf() && opening.page() != null ? String.valueOf(opening.page()) : opening.cfi();
            ReaderOpened opened = progressService.openReader(link, settings, new BookReadEvent.Place(position, opening.percentage()),
                    Boolean.TRUE.equals(opening.stayedOpen()));
            tellingOfFailure(opened.entries());
            return opened.place();
        });
    }

    /**
     * Takes over the position of Moon+'s that the reader asked about.
     *
     * @param moonPlace {@link MoonReaderPlace#moonPlace}
     */
    public List<MoonSyncHistoryEntry> jump(long bookId, long bookFileId, String moonPlace) {
        MoonSyncSettings settings = currentSettings();
        return tellingOfFailure(fileInReader(bookId, bookFileId, settings).map(link -> progressService.jump(link, settings, moonPlace)).orElse(List.of()));
    }

    /**
     * Keeps Grimmory's position instead of the one of Moon+'s that the reader asked about, and sends it to Moon+ if its format is sent.
     *
     * @param moonPlace {@link MoonReaderPlace#moonPlace}
     */
    public List<MoonSyncHistoryEntry> stay(long bookId, long bookFileId, String moonPlace) {
        MoonSyncSettings settings = currentSettings();
        return fileInReader(bookId, bookFileId, settings).map(link -> progressService.stay(link, settings, moonPlace)).orElse(List.of());
    }

    /** Tells whoever asks, wherever they are by then, if a sync they started failed. Gives back what came of it. */
    private List<MoonSyncHistoryEntry> tellingOfFailure(List<MoonSyncHistoryEntry> entries) {
        tellOfFailure(authenticationService.getAuthenticatedUser().getUsername(), entries);
        return entries;
    }

    private void tellOfFailure(String username, List<MoonSyncHistoryEntry> entries) {
        entries.stream().filter(entry -> entry.result().isFailure()).findFirst().map(MoonSyncFailure::of).ifPresent(failure -> sendFailure(username, failure));
    }

    private void sendFailure(String username, MoonSyncFailure failure) {
        notificationService.sendMessageToUser(username, Topic.MOON_SYNC_FAILED, failure);
    }

    private Optional<MoonLinkedFile> fileInReader(long bookId, long bookFileId, MoonSyncSettings settings) {
        return linkedFile(bookId, bookFileId, settings).filter(link -> MoonProgressService.isSynced(link.type(), settings));
    }

    /** One that is open in the reader. Only for the linked user: an admin who opens a book reads it at a place of their own. */
    private Optional<MoonLinkedFile> linkedFile(long bookId, long bookFileId, MoonSyncSettings settings) {
        if (!isLinkedUser(settings)) {
            return Optional.empty();
        }
        return linkService.filesToSync(bookId, settings).stream().filter(link -> link.bookFileId() == bookFileId).findFirst();
    }

    private boolean isLinkedUser(MoonSyncSettings settings) {
        return isLinked(authenticationService.getAuthenticatedUser().getId(), settings);
    }

    private static boolean isLinked(Long userId, MoonSyncSettings settings) {
        return Objects.equals(userId, settings.getConnection().getLinkedUserId());
    }

    /** The files that whoever asks may sync. What was chosen about one of them does nothing for the others. */
    private List<MoonSyncHistoryEntry> forEachFile(long bookId, BiFunction<MoonLinkedFile, MoonSyncSettings, List<MoonSyncHistoryEntry>> step) {
        MoonSyncSettings settings = currentSettings();
        return linkService.filesToSync(bookId, authenticationService.getAuthenticatedUser(), settings).stream()
                .flatMap(link -> step.apply(link, settings).stream()).toList();
    }

    /**
     * Syncs the files of a book that someone has read on in, without anyone being logged in. Does nothing unless that was the
     * linked user, and only for formats that are sent to Moon+. A book that Moon+ doesn't know yet is started there, if that is on, with its highlights
     * if their file may be made, and one that it knows by now is linked. Any file of the book that Moon+ has downloaded under another name since is synced, and its files in
     * Moon+'s folder get that name.
     *
     * @param firstRead by book file, the first place saved since the last such sync
     */
    void syncAfterReading(long userId, long bookId, Map<Long, BookReadEvent> firstRead) {
        MoonSyncSettings settings = currentSettings();
        if (!isLinked(userId, settings)) {
            return;
        }
        Set<Long> started = !settings.getProgress().isStartInMoon() ? Set.of() : start(bookId, settings, MoonSyncKind.PROGRESS, file -> {
            BookReadEvent read = firstRead.get(file.bookFileId());
            return read != null && progressService.isToBeStarted(file, settings, read);
        });
        linkService.linkIfFound(bookId, file -> firstRead.containsKey(file.getId()) && MoonProgressService.isSent(file.getBookType(), settings), settings);
        Renamed renamed = renaming.toNamesOnPhone(bookId, _ -> true, settings, link -> {
            BookReadEvent read = firstRead.get(link.bookFileId());
            List<MoonSyncHistoryEntry> ofProgress = read == null ? progressService.syncUnasked(link, settings) : progressService.syncAfterReading(link, settings, read);
            return highlightService.syncAfter(ofProgress, link, settings);
        });
        // It was read on in before, so its place goes there whatever was done with it now.
        List<MoonSyncHistoryEntry> startedAnew = syncAnew(bookId, renamed.linkedAnew(), settings);
        Map<Boolean, List<MoonLinkedFile>> bySent = linkService.filesToSync(bookId, settings).stream()
                .filter(link -> firstRead.containsKey(link.bookFileId()) && MoonProgressService.isSynced(link.type(), settings))
                .collect(Collectors.partitioningBy(link -> MoonProgressService.isSent(link.type(), settings)));
        bySent.get(false).forEach(link -> progressService.noteReading(link, settings, firstRead.get(link.bookFileId())));
        List<MoonSyncHistoryEntry> entries = Stream.of(renamed.entries().stream(), startedAnew.stream(), bySent.get(true).stream()
                .filter(link -> !renamed.linkedAnew().contains(link.bookFileId())).flatMap(link -> {
                    List<MoonSyncHistoryEntry> ofProgress = progressService.syncAfterReading(link, settings, firstRead.get(link.bookFileId()));
                    return (started.contains(link.bookFileId()) ? withHighlights(ofProgress, link, settings) : ofProgress).stream();
                })).flatMap(Function.identity()).toList();
        usernameOf(userId).ifPresent(username -> tellOfFailure(username, entries));
    }

    /**
     * Moon+ has downloaded a file from the catalog. The book is synced, and its files in Moon+'s folder get the name of the download, so that Moon+ asks when that is
     * first opened. If it was to be started and has no position yet, it is started now. If the book's highlight file may be made, its highlights are synced, too, which
     * also brings the size in that file up to date. Without anyone being logged in, and only for the linked user.
     */
    void syncAfterDownload(long userId, long bookId, long bookFileId) {
        MoonSyncSettings settings = currentSettings();
        if (!isLinked(userId, settings)) {
            return;
        }
        renaming.forgetFailures(bookFileId);
        // Moon+ can have had another edition under that name, and has this one now.
        linkService.linkIfFound(bookId, file -> file.getId() == bookFileId, settings);
        Renamed renamed = renaming.toNamesOnPhone(bookId, file -> file.getId() == bookFileId, settings,
                link -> highlightService.syncAfter(progressService.sync(link, settings), link, settings));
        List<MoonSyncHistoryEntry> entries = new ArrayList<>(renamed.entries());
        if (MoonWarningService.folderProblem(entries).isEmpty()) {
            // Also after renaming: what there was no file of under the old name wasn't made there.
            entries.addAll(syncAnew(bookId, Set.of(bookFileId), settings));
        }
        usernameOf(userId).ifPresent(username -> tellOfFailure(username, entries));
    }

    /** Files of a book that Moon+ may have nothing for yet under the name that they are linked to by now, or something that nobody has looked at. */
    private List<MoonSyncHistoryEntry> syncAnew(long bookId, Set<Long> bookFileIds, MoonSyncSettings settings) {
        return linkService.filesToSync(bookId, settings).stream().filter(link -> bookFileIds.contains(link.bookFileId()))
                .flatMap(link -> withHighlights(progressService.sync(link, settings), link, settings).stream()).toList();
    }

    /**
     * What an app gets that downloads a file from the catalog, when that isn't the file in the library: for Moon+ of the linked user, a PDF has the highlights in it.
     *
     * @return empty for the file as it is
     */
    public Optional<PdfForPhone> pdfForPhone(long userId, long bookId, long bookFileId, @Nullable String userAgent) {
        MoonSyncSettings settings = currentSettings();
        if (!MoonDownloads.isMoon(userAgent) || !isLinked(userId, settings)) {
            return Optional.empty();
        }
        return Stream.concat(linkService.filesToSync(bookId, settings).stream(), linkService.filesToLink(bookId, settings).stream())
                .filter(file -> file.bookFileId() == bookFileId && file.isPdf()).findFirst().flatMap(file -> {
                    takeOverBefore(file, settings);
                    return pdfHighlightService.copyForPhone(file, settings)
                            .map(pdf -> new PdfForPhone(pdf.file(), pdf.fileName(), () -> highlightService.withoutSync(file, pdf.arrived())));
                });
    }

    /** What was highlighted on the phone since the last sync would be missing in the PDF that it gets instead. Moon+ waits for that, but not forever. */
    private void takeOverBefore(MoonLinkedFile file, MoonSyncSettings settings) {
        if (file.matchId() == MoonLinkedFile.NO_MATCH || !MoonHighlightService.isSynced(file, settings)) {
            return;
        }
        FutureTask<List<MoonSyncHistoryEntry>> sync = new FutureTask<>(() -> highlightService.sync(file, settings));
        Thread.ofVirtual().name("moon-before-download").start(sync);
        try {
            sync.get(LONGEST_SYNC_BEFORE_DOWNLOAD.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            log.warn("Moon+ sync: '{}' is downloaded without waiting any longer for its highlights from Moon+: {}", file.moonFileName(), e.toString());
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    /** Of a book that was just started or downloaded, so that they are there, too, when it is first opened on the phone. */
    private List<MoonSyncHistoryEntry> withHighlights(List<MoonSyncHistoryEntry> ofProgress, MoonLinkedFile link, MoonSyncSettings settings) {
        return MoonHighlightService.mayMakeFile(link, settings) ? highlightService.syncAfter(ofProgress, link, settings) : ofProgress;
    }

    private Optional<String> usernameOf(long userId) {
        return userRepository.findById(userId).map(BookLoreUserEntity::getUsername);
    }

    /**
     * Once it is linked, syncing it makes Moon+'s file.
     *
     * @param kind          what it is started with
     * @param isToBeStarted may need Moon+'s folder, too
     * @return whether it was to be, and nothing went wrong
     */
    private boolean linkToStart(MoonLinkedFile file, MoonSyncSettings settings, MoonSyncKind kind, Predicate<MoonLinkedFile> isToBeStarted) {
        try {
            if (!isToBeStarted.test(file)) {
                return false;
            }
            linkService.link(file, settings, false);
            return true;
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't start '{}' in Moon+ ({}): {}", file.moonFileName(), e.getProblem(), e.getMessage());
            // It has no history yet that could say so, and no link that could have a warning.
            if (e.getProblem().affectsEveryBook()) {
                warningService.folderFailed(file.userId(), e.getProblem());
            }
            usernameOf(file.userId()).ifPresent(username -> sendFailure(username, new MoonSyncFailure(file.moonFileName(),
                    kind, MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, e.getProblem(), file.moonFileName())));
            return false;
        }
    }

    /**
     * Files of a book that Moon+ doesn't know yet.
     *
     * @param isToBeStarted may need Moon+'s folder, too
     * @return the IDs of the book files that were to be, and with which nothing went wrong
     */
    private Set<Long> start(long bookId, MoonSyncSettings settings, MoonSyncKind kind, Predicate<MoonLinkedFile> isToBeStarted) {
        return linkService.filesToStart(bookId, settings).stream().filter(file -> linkToStart(file, settings, kind, isToBeStarted))
                .map(MoonLinkedFile::bookFileId).collect(Collectors.toSet());
    }

    /**
     * Both sides of each linked file of a book as they are now, and each step from Moon+'s position to the place in Grimmory, to
     * find out why a place is wrong. Changes nothing. Also for formats that aren't synced; empty while sync is off, and for a
     * book that isn't linked or that the linked user can't open.
     */
    public List<MoonInspection> inspect(long bookId) {
        MoonSyncSettings settings = currentSettings();
        return linkService.filesToSync(bookId, settings).stream().map(link -> inspector.inspect(link, settings)).toList();
    }

    /**
     * The history of a book, newest first, as far as it concerns whoever asks. Also while sync is off.
     *
     * @param before {@link MoonSyncHistoryPage#next} of the page before, or null for the first
     */
    public MoonSyncHistoryPage historyOf(long bookId, Long before) {
        return linkedUserFor(currentSettings()).map(userId -> history.ofBook(userId, bookId, before)).orElse(MoonSyncHistoryPage.EMPTY);
    }

    /** The linked user, if their sync is any business of whoever asks. */
    private Optional<Long> linkedUserFor(MoonSyncSettings settings) {
        return Optional.ofNullable(settings.getConnection().getLinkedUserId())
                .filter(_ -> MoonBookLinkService.concerns(authenticationService.getAuthenticatedUser(), settings));
    }

    /** As {@link #historyOf}, of every book. */
    public MoonSyncHistoryPage history(Long before) {
        Long userId = currentSettings().getConnection().getLinkedUserId();
        return userId == null ? MoonSyncHistoryPage.EMPTY : history.ofAllBooks(userId, before);
    }

    private MoonSyncSettings currentSettings() {
        return appSettingService.getAppSettings().getMoonSyncSettings();
    }

    private static void normalize(MoonSyncSettings.Connection connection) {
        connection.setServiceAccountFile(trimToNull(connection.getServiceAccountFile()));
        String folder = trimToNull(connection.getDriveFolderId());
        if (folder != null) {
            Matcher link = FOLDER_LINK.matcher(folder);
            folder = link.matches() ? link.group(1) : folder;
            if (!FOLDER_ID.matcher(folder).matches()) {
                throw ApiError.GENERIC_BAD_REQUEST.createException("That isn't the ID of a Google Drive folder");
            }
        }
        connection.setDriveFolderId(folder);
    }

    private void validate(MoonSyncSettings.Connection connection, MoonSyncSettings.Connection before) {
        // A user deleted since they were linked mustn't keep the other settings from being saved.
        boolean checkUser = !Objects.equals(connection.getLinkedUserId(), before.getLinkedUserId())
                || connection.isEnabled() && !before.isEnabled();
        if (checkUser && connection.getLinkedUserId() != null && !userRepository.existsById(connection.getLinkedUserId())) {
            throw ApiError.GENERIC_BAD_REQUEST.createException("The linked user doesn't exist");
        }
        if (connection.isEnabled() && (connection.getLinkedUserId() == null || connection.getDriveFolderId() == null)) {
            throw ApiError.GENERIC_BAD_REQUEST.createException("Moon+ sync needs a linked user and a Drive folder before it can be turned on");
        }
    }

    private static String trimToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }
}
