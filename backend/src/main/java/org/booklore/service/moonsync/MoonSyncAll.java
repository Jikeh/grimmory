package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.moonsync.MoonSyncAllRun;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * Links Moon+'s new books and syncs every linked one, in the background: when an admin asks for it, when sync is turned on, and
 * at an interval if that is on.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonSyncAll {

    private final AppSettingService appSettingService;
    private final MoonBookLinkService linkService;
    private final MoonProgressService progressService;
    private final MoonWarningService warnings;

    private final ExecutorService inOrder = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("moon-sync-all").factory());
    /** Lost in a restart, so that the first background sync after it makes up for what was lost with it. */
    private volatile MoonSyncAllRun last = MoonSyncAllRun.NONE;
    /** Whose books {@link #last} is about. */
    private MoonSyncSettings.@Nullable Connection connection;

    /** The run that is under way, or else the last one. */
    MoonSyncAllRun last() {
        return last;
    }

    /** Does nothing while sync is off, or when that is under way already. */
    MoonSyncAllRun start() {
        return start(Instant.now());
    }

    private synchronized MoonSyncAllRun start(Instant now) {
        MoonSyncSettings settings = currentSettings();
        if (!MoonBookLinkService.isActive(settings)) {
            return MoonSyncAllRun.NONE;
        }
        // One for another folder or user ends by itself, and this one waits for it.
        if (!last.running() || !settings.getConnection().equals(connection)) {
            MoonSyncSettings.Connection connected = settings.getConnection();
            connection = connected;
            last = new MoonSyncAllRun(true, 0, 0, 0, null, now);
            inOrder.execute(() -> run(connected, now));
        }
        return last;
    }

    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    void sweep() {
        sweepIfDue(Instant.now());
    }

    synchronized void sweepIfDue(Instant now) {
        MoonSyncSettings.Running running = currentSettings().getRunning();
        Instant lastStart = last.startedAt();
        if (running.isSweepEnabled() && (lastStart == null || !now.isBefore(lastStart.plus(Duration.ofMinutes(running.getSweepIntervalMinutes()))))) {
            start(now);
        }
    }

    private void run(MoonSyncSettings.Connection connected, Instant startedAt) {
        long userId = connected.getLinkedUserId();
        try {
            MoonSyncSettings settings = currentSettings();
            if (!settings.getConnection().equals(connected)) {
                return;
            }
            linkService.linkNewBooks(settings);
            List<Long> bookIds = linkService.booksToSync(settings);
            show(startedAt, _ -> new MoonSyncAllRun(true, 0, bookIds.size(), 0, null, startedAt));
            if (syncEach(bookIds, connected, startedAt)) {
                log.info("Moon+ sync: synced all {} books", bookIds.size());
                warnings.settle(userId, MoonWarningKind.SYNC_ALL_FAILED, Optional.empty());
            }
        } catch (MoonStoreException e) {
            // Linking has warned about it.
            log.warn("Moon+ sync: can't read the folder to sync all books ({}): {}", e.getProblem(), e.getMessage());
            show(startedAt, _ -> new MoonSyncAllRun(true, 0, 0, 0, e.getProblem(), startedAt));
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing all books failed", e);
            warnings.settle(userId, MoonWarningKind.SYNC_ALL_FAILED, Optional.of(new Cause(null, null)));
        } finally {
            show(startedAt, run -> new MoonSyncAllRun(false, run.done(), run.total(), run.failed(), run.problem(), startedAt));
        }
    }

    /**
     * @return whether it came to the end, whatever came of each book. Not when Moon+'s folder can't be used any more, or sync was
     *         turned off or connected elsewhere meanwhile
     * @throws RuntimeException the first one that a book's sync didn't say itself, once all others are synced
     */
    private boolean syncEach(List<Long> bookIds, MoonSyncSettings.Connection connected, Instant startedAt) {
        RuntimeException unexpected = null;
        for (long bookId : bookIds) {
            MoonSyncSettings settings = currentSettings();
            if (!settings.getConnection().equals(connected)) {
                return false;
            }
            List<MoonSyncHistoryEntry> entries = List.of();
            boolean failed;
            try {
                entries = linkService.filesToSync(bookId, settings).stream().flatMap(link -> progressService.sync(link, settings).stream()).toList();
                failed = entries.stream().anyMatch(entry -> entry.result().isFailure());
            } catch (RuntimeException e) {
                log.warn("Moon+ sync: syncing book {} with all others failed: {}", bookId, e.toString());
                unexpected = unexpected == null ? e : unexpected;
                failed = true;
            }
            Problem problem = entries.stream().map(MoonSyncHistoryEntry::problem).filter(Objects::nonNull).filter(Problem::affectsEveryBook)
                    .findFirst().orElse(null);
            int failures = failed ? 1 : 0;
            show(startedAt, run -> new MoonSyncAllRun(true, run.done() + 1, run.total(), run.failed() + failures, problem, startedAt));
            if (problem != null) {
                log.warn("Moon+ sync: ended syncing all books early, as the folder can't be used ({})", problem);
                return false;
            }
        }
        if (unexpected != null) {
            throw unexpected;
        }
        return true;
    }

    /** Not how far an earlier run is, which is about to end. */
    private synchronized void show(Instant startedAt, UnaryOperator<MoonSyncAllRun> change) {
        if (startedAt.equals(last.startedAt())) {
            last = change.apply(last);
        }
    }

    private MoonSyncSettings currentSettings() {
        return appSettingService.getAppSettings().getMoonSyncSettings();
    }
}
