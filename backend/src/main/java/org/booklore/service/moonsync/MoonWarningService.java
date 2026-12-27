package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.mapper.MoonSyncWarningMapper;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonSyncWarningEntity;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.enums.PermissionType;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonSyncWarningRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.NotificationService;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * What is wrong with Moon+ sync right now. A sync says what it found, both ways: what is wrong opens a warning, or keeps the one
 * there is, and what works again clears it. The browsers of the linked user and of admins are told when that changes anything.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonWarningService {

    private final MoonSyncWarningRepository repository;
    private final MoonBookMatchRepository matchRepository;
    private final UserRepository userRepository;
    private final MoonSyncWarningMapper mapper;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;

    /** Why there is a warning. */
    record Cause(@Nullable MoonSyncResult result, @Nullable Problem problem) {

        static Cause of(MoonSyncHistoryEntry entry) {
            return new Cause(entry.result(), entry.problem());
        }
    }

    /** What is wrong with Moon+'s folder, if that keeps every book from being synced. */
    static Optional<Problem> folderProblem(List<MoonSyncHistoryEntry> entries) {
        return entries.stream().map(MoonSyncHistoryEntry::problem).filter(problem -> problem != null && problem.affectsEveryBook()).findFirst();
    }

    /**
     * What a sync says about the folder: that it can't be used, or can again.
     *
     * @param sawFolder whether the folder answered; without that and a problem, nothing is known
     */
    static Map<MoonWarningKind, Optional<Cause>> aboutFolder(List<MoonSyncHistoryEntry> entries, boolean sawFolder) {
        Optional<Cause> folder = folderProblem(entries).map(problem -> new Cause(null, problem));
        return folder.isPresent() || sawFolder ? Map.of(MoonWarningKind.FOLDER_UNAVAILABLE, folder) : Map.of();
    }

    /** Every open warning, the newest first. */
    @Transactional(readOnly = true)
    public List<MoonSyncWarning> open(long userId) {
        return repository.findByUserIdAndClearedAtIsNullOrderByCreatedAtDescIdDesc(userId).stream().map(mapper::toDto).toList();
    }

    /** @param found by kind, empty for what works; kinds that it says nothing about stay as they are */
    void settle(MoonLinkedFile link, Supplier<Map<MoonWarningKind, Optional<Cause>>> found) {
        settle(link.userId(), link, found);
    }

    /** As {@link #settle(MoonLinkedFile, Supplier)}, about every book. */
    void settle(long userId, MoonWarningKind kind, Optional<Cause> found) {
        settle(userId, null, () -> Map.of(kind, found));
    }

    void folderFailed(long userId, Problem problem) {
        settle(userId, MoonWarningKind.FOLDER_UNAVAILABLE, Optional.of(new Cause(null, problem)));
    }

    /**
     * One at a time, so that no kind is opened twice. Never fails: that something went wrong is said in the history and the log,
     * too, and what was synced is synced.
     */
    private synchronized void settle(long userId, @Nullable MoonLinkedFile link, Supplier<Map<MoonWarningKind, Optional<Cause>>> found) {
        try {
            if (Boolean.TRUE.equals(transactionTemplate.execute(_ -> store(userId, link, found.get())))) {
                tell(userId);
            }
        } catch (RuntimeException e) {
            log.error("Moon+ sync: can't store what is wrong", e);
        }
    }

    /** @return whether that changed anything */
    private boolean store(long userId, @Nullable MoonLinkedFile link, Map<MoonWarningKind, Optional<Cause>> found) {
        List<MoonSyncWarningEntity> open = repository.findOpen(userId, link == null ? null : link.matchId());
        boolean changed = false;
        for (Map.Entry<MoonWarningKind, Optional<Cause>> each : found.entrySet()) {
            MoonWarningKind kind = each.getKey();
            Cause cause = each.getValue().orElse(null);
            MoonSyncWarningEntity warning = open.stream().filter(one -> one.getKind() == kind).findFirst().orElse(null);
            if (cause == null) {
                if (warning != null) {
                    warning.setClearedAt(Instant.now());
                    changed = true;
                }
            } else if (warning == null) {
                changed |= raise(userId, kind.isGeneral() ? null : link, kind, cause);
            } else if (!cause.equals(new Cause(warning.getResult(), warning.getProblem()))) {
                warning.setResult(cause.result());
                warning.setProblem(cause.problem());
                changed = true;
            }
        }
        return changed;
    }

    /** @return false when the user or the link is gone, or the link is to another file in Moon+ by now, and the warning with it */
    private boolean raise(long userId, @Nullable MoonLinkedFile link, MoonWarningKind kind, Cause cause) {
        MoonBookMatchEntity match = link == null ? null
                : matchRepository.findById(link.matchId()).filter(now -> now.getMoonFileName().equals(link.moonFileName())).orElse(null);
        if (link == null ? !userRepository.existsById(userId) : match == null) {
            return false;
        }
        repository.save(MoonSyncWarningEntity.builder().userId(userId).match(match).kind(kind)
                .result(cause.result()).problem(cause.problem()).createdAt(Instant.now()).build());
        return true;
    }

    /** What was wrong with a link's old file in Moon+ says nothing about its new one. For the transaction that changes the link; {@link #tell} after it. */
    void forget(long matchId) {
        repository.deleteOfMatch(matchId);
    }

    /** That there is something to look at, as not everyone may see everything. Nobody is logged in when a sync runs by itself. */
    void tell(long userId) {
        Map<String, Object> nothingMore = Map.of();
        userRepository.findById(userId).map(BookLoreUserEntity::getUsername)
                .ifPresent(name -> notificationService.sendMessageToUser(name, Topic.MOON_SYNC_WARNINGS, nothingMore));
        notificationService.sendMessageToPermissions(Topic.MOON_SYNC_WARNINGS, nothingMore, Set.of(PermissionType.ADMIN));
    }

    @Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)
    @Transactional
    public void prune() {
        int deleted = repository.deleteClearedBefore(Instant.now().minus(MoonSyncHistory.KEEP));
        log.debug("Moon+ sync: deleted {} old warnings", deleted);
    }
}
