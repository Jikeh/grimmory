package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonConnectionTestResult;
import org.booklore.model.dto.moonsync.MoonLinkOverview;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncChoices;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.dto.moonsync.MoonSyncSettingsResponse;
import org.booklore.model.dto.settings.AppSettingKey;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.repository.UserRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.event.BookReadEvent;
import org.booklore.service.moonsync.store.MoonConnection;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Moon+ Reader sync, as the rest of Grimmory sees it. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonSyncService {

    /** What the browser's address bar shows for a folder, or "Copy link" gives. */
    private static final Pattern FOLDER_LINK = Pattern.compile("https://drive\\.google\\.com/(?:.*/folders/|.*[?&]id=)([^/?&#]+).*");
    private static final Pattern FOLDER_ID = Pattern.compile("[A-Za-z0-9_-]+");

    private final AppSettingService appSettingService;
    private final AppProperties appProperties;
    private final UserRepository userRepository;
    private final AuthenticationService authenticationService;
    private final MoonStoreFactory storeFactory;
    private final MoonBookLinkService linkService;
    private final MoonProgressService progressService;
    private final MoonSyncHistory history;

    public MoonSyncSettingsResponse settings() {
        return new MoonSyncSettingsResponse(currentSettings(), trimToNull(appProperties.getMoonSync().getServiceAccountFile()));
    }

    /**
     * Stores the settings. When that turns Moon+ sync on, or points it elsewhere, Moon+'s books are linked in the
     * background; {@link #links()} says whether that is still going on, and what is wrong if the folder can't be read.
     */
    public synchronized MoonSyncSettingsResponse saveSettings(MoonSyncSettings settings) {
        MoonSyncSettings before = currentSettings();
        normalize(settings.getConnection());
        validate(settings.getConnection(), before.getConnection());
        appSettingService.updateSetting(AppSettingKey.MOON_SYNC_SETTINGS, settings);
        if (!settings.getConnection().equals(before.getConnection())) {
            linkService.linkNewBooksInBackground(settings);
        }
        return settings();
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
     * but that user and admins.
     *
     * @return what was done or decided; empty when Moon+ has nothing new
     */
    public List<MoonSyncHistoryEntry> pull(long bookId) {
        return forEachFile(bookId, progressService::pull);
    }

    /**
     * {@link #pull}, and then sends Grimmory's position to Moon+ where that is the news.
     *
     * @return what was done or decided; empty when neither side has anything new
     */
    public List<MoonSyncHistoryEntry> sync(long bookId) {
        return forEachFile(bookId, progressService::sync);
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

    /** Whether Grimmory's reader is to ask Moon+ for its position in a file. Doesn't look at Moon+'s folder. */
    public MoonReaderSync readerSync(long bookId, long bookFileId) {
        MoonSyncSettings settings = currentSettings();
        return new MoonReaderSync(fileInReader(bookId, bookFileId, settings).isPresent(), settings.getRunning().getPullWaitSeconds());
    }

    /**
     * {@link #pull} for a file that Grimmory's reader is about to open. Moon+'s position isn't taken over yet when someone is to
     * choose first, with {@link #jump} or {@link #stay}.
     *
     * @param opening the place that the reader opens, by what it knows
     * @return empty when it can open that
     */
    public Optional<MoonReaderPlace> openReader(long bookId, long bookFileId, MoonReaderOpening opening) {
        MoonSyncSettings settings = currentSettings();
        return fileInReader(bookId, bookFileId, settings)
                .flatMap(link -> progressService.openReader(link, settings, new BookReadEvent.Place(opening.cfi(), opening.percentage())));
    }

    /**
     * Takes over the position of Moon+'s that the reader asked about.
     *
     * @param moonPlace {@link MoonReaderPlace#moonPlace}
     */
    public List<MoonSyncHistoryEntry> jump(long bookId, long bookFileId, String moonPlace) {
        MoonSyncSettings settings = currentSettings();
        return fileInReader(bookId, bookFileId, settings).map(link -> progressService.jump(link, settings, moonPlace)).orElse(List.of());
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

    /** Only for the linked user: an admin who opens a book reads it at a place of their own. */
    private Optional<MoonLinkedFile> fileInReader(long bookId, long bookFileId, MoonSyncSettings settings) {
        BookLoreUser reader = authenticationService.getAuthenticatedUser();
        if (!Objects.equals(reader.getId(), settings.getConnection().getLinkedUserId())) {
            return Optional.empty();
        }
        return linkService.filesToSync(bookId, reader, settings).stream()
                .filter(link -> link.bookFileId() == bookFileId && MoonProgressService.isSynced(link.type(), settings)).findFirst();
    }

    /** The files that whoever asks may sync. What was chosen about one of them does nothing for the others. */
    private List<MoonSyncHistoryEntry> forEachFile(long bookId, BiFunction<MoonLinkedFile, MoonSyncSettings, List<MoonSyncHistoryEntry>> step) {
        MoonSyncSettings settings = currentSettings();
        return linkService.filesToSync(bookId, authenticationService.getAuthenticatedUser(), settings).stream()
                .flatMap(link -> step.apply(link, settings).stream()).toList();
    }

    /**
     * Syncs the files of a book that someone has read on in, without anyone being logged in. Does nothing unless that was the
     * linked user, and only for formats that are sent to Moon+. A book that Moon+ doesn't know yet is started there, if that is on.
     *
     * @param firstRead by book file, the first place saved since the last such sync
     */
    void syncAfterReading(long userId, long bookId, Map<Long, BookReadEvent> firstRead) {
        MoonSyncSettings settings = currentSettings();
        if (!Objects.equals(settings.getConnection().getLinkedUserId(), userId)) {
            return;
        }
        List<MoonLinkedFile> started = !settings.getProgress().isStartInMoon() ? List.of() : linkService.filesToStart(bookId, settings).stream()
                .filter(file -> firstRead.containsKey(file.bookFileId()) && start(file, settings, firstRead.get(file.bookFileId()))).toList();
        linkService.filesToSync(bookId, settings).stream()
                .filter(link -> firstRead.containsKey(link.bookFileId()) && MoonProgressService.isSent(link.type(), settings))
                .forEach(link -> progressService.syncAfterReading(link, settings, firstRead.get(link.bookFileId())));
        if (!started.isEmpty()) {
            linkService.fileAdded();
        }
    }

    /** @return whether the file is linked now, so that syncing it makes Moon+'s file */
    private boolean start(MoonLinkedFile file, MoonSyncSettings settings, BookReadEvent firstRead) {
        try {
            return progressService.isToBeStarted(file, settings, firstRead) && linkService.link(file, settings);
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't start '{}' in Moon+ ({}): {}", file.moonFileName(), e.getProblem(), e.getMessage());
            return false;
        }
    }

    /**
     * The history of a book, newest first, as far as it concerns whoever asks. Also while sync is off.
     *
     * @param before {@link MoonSyncHistoryPage#next} of the page before, or null for the first
     */
    public MoonSyncHistoryPage historyOf(long bookId, Long before) {
        MoonSyncSettings settings = currentSettings();
        Long userId = settings.getConnection().getLinkedUserId();
        return userId == null || !MoonBookLinkService.concerns(authenticationService.getAuthenticatedUser(), settings)
                ? MoonSyncHistoryPage.EMPTY
                : history.ofBook(userId, bookId, before);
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
