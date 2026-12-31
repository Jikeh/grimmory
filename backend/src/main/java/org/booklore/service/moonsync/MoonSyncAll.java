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
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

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
    private final MoonHighlightService highlightService;
    private final MoonRenaming renaming;
    private final MoonWarningService warnings;

    private final ExecutorService inOrder = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("moon-sync-all").factory());
    /** Lost in a restart, so that the first background sync after it makes up for what was lost with it. */
    private volatile MoonSyncAllRun last = MoonSyncAllRun.NONE;
    /** Whose books {@link #last} is about. */
    private MoonSyncSettings.@Nullable Connection connection;
    /** What {@link #last} synced of each book so far. It leaves out what it found off, which is to be synced once it is on. */
    private Set<MoonSyncPart> synced = Set.of();
    /** {@link #last} is to end before its next book. */
    private boolean stopping;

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
        // One for another folder or user, or that came too early to sync anything, ends once this one is started, which waits for it.
        if (!last.running() || stopping || !settings.getConnection().equals(connection) || !synced.containsAll(MoonSyncPart.on(settings))) {
            MoonSyncSettings.Connection connected = settings.getConnection();
            connection = connected;
            synced = EnumSet.allOf(MoonSyncPart.class);
            stopping = false;
            last = MoonSyncAllRun.started(now, settings.getRunning().isDryRun());
            inOrder.execute(() -> run(connected, now));
        }
        return last;
    }

    /**
     * Stores settings that turn Dry run off. A run that is under way ends, whatever it was started as: with the settings as they are by now,
     * it would send what nobody has confirmed. No book is begun in between.
     */
    synchronized void stopAndStore(Runnable store) {
        try {
            store.run();
        } finally {
            // Not whether it worked: what couldn't be stored in the end can be what is read from now on.
            stopping |= !currentSettings().getRunning().isDryRun();
        }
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
            List<Long> bookIds = chooseBooks(startedAt);
            if (syncEach(bookIds, connected, startedAt)) {
                log.info("Moon+ sync: synced all {} books", bookIds.size());
                warnings.settle(userId, MoonWarningKind.SYNC_ALL_FAILED, Optional.empty());
            }
        } catch (MoonStoreException e) {
            // Linking has warned about it.
            log.warn("Moon+ sync: can't read the folder to sync all books ({}): {}", e.getProblem(), e.getMessage());
            show(startedAt, run -> run.stoppedBy(e.getProblem()));
        } catch (RuntimeException e) {
            log.error("Moon+ sync: syncing all books failed", e);
            warnings.settle(userId, MoonWarningKind.SYNC_ALL_FAILED, Optional.of(new Cause(null, null)));
            show(startedAt, MoonSyncAllRun::brokenOff);
        } finally {
            show(startedAt, MoonSyncAllRun::ended);
        }
    }

    /** By the settings as they are now: linking can take long, and {@link #start} has to know whether someone was too late. */
    private synchronized List<Long> chooseBooks(Instant startedAt) {
        MoonSyncSettings settings = currentSettings();
        noteWhatItLeavesOut(settings, startedAt);
        List<Long> bookIds = linkService.syncedBooks(settings);
        show(startedAt, run -> run.withTotal(bookIds.size(), settings.getRunning().isDryRun()));
        return bookIds;
    }

    /** The settings to sync the next book with; empty when sync or Dry run was turned off, it is connected elsewhere, or a later run waits, which ends the run. */
    private synchronized Optional<MoonSyncSettings> settingsToGoOn(MoonSyncSettings.Connection connected, Instant startedAt) {
        MoonSyncSettings settings = currentSettings();
        noteWhatItLeavesOut(settings, startedAt);
        return Optional.of(settings).filter(now -> !stopping && startedAt.equals(last.startedAt())
                && now.getConnection().equals(connected) && !MoonSyncPart.on(now).isEmpty());
    }

    private void noteWhatItLeavesOut(MoonSyncSettings settings, Instant startedAt) {
        if (startedAt.equals(last.startedAt())) {
            synced.retainAll(MoonSyncPart.on(settings));
        }
    }

    /**
     * @return whether it came to the end, whatever came of each book. Not when Moon+'s folder can't be used any more, or it ended
     *         early for another reason, see {@link #settingsToGoOn}
     * @throws RuntimeException the first one that a book's sync didn't say itself, once all others are synced
     */
    private boolean syncEach(List<Long> bookIds, MoonSyncSettings.Connection connected, Instant startedAt) {
        RuntimeException unexpected = null;
        for (long bookId : bookIds) {
            MoonSyncSettings settings = settingsToGoOn(connected, startedAt).orElse(null);
            if (settings == null) {
                return false;
            }
            List<MoonSyncHistoryEntry> entries = List.of();
            boolean failed;
            try {
                List<MoonSyncHistoryEntry> renamed = renaming.toNamesOnPhone(bookId, _ -> true, settings, link -> syncUnasked(link, settings)).entries();
                // If the folder can't be used, these say so as well.
                entries = linkService.filesToSync(bookId, settings).stream().flatMap(link -> syncUnasked(link, settings).stream()).toList();
                failed = Stream.concat(renamed.stream(), entries.stream()).anyMatch(entry -> entry.result().isFailure());
            } catch (RuntimeException e) {
                log.warn("Moon+ sync: syncing book {} with all others failed: {}", bookId, e.toString());
                unexpected = unexpected == null ? e : unexpected;
                failed = true;
            }
            boolean hasFailed = failed;
            show(startedAt, run -> run.oneMore(hasFailed, settings.getRunning().isDryRun()));
            Problem problem = MoonWarningService.folderProblem(entries).orElse(null);
            if (problem != null) {
                show(startedAt, run -> run.stoppedBy(problem));
                log.warn("Moon+ sync: ended syncing all books early, as the folder can't be used ({})", problem);
                return false;
            }
        }
        if (unexpected != null) {
            throw unexpected;
        }
        return true;
    }

    private List<MoonSyncHistoryEntry> syncUnasked(MoonLinkedFile link, MoonSyncSettings settings) {
        return highlightService.syncAfter(progressService.syncUnasked(link, settings), link, settings);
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
