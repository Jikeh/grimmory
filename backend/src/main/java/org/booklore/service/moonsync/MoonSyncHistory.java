package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.mapper.MoonSyncHistoryMapper;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncHistoryPage;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.repository.BookFileRepository;
import org.booklore.repository.MoonSyncHistoryRepository;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** What Moon+ sync did, per book file, for 90 days. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonSyncHistory {

    static final Duration KEEP = Duration.ofDays(90);
    private static final int PAGE_SIZE = 50;

    private final MoonSyncHistoryRepository repository;
    private final BookFileRepository bookFileRepository;
    private final MoonSyncHistoryMapper mapper;

    /**
     * Adds an entry. One that only repeats the last of its kind and direction takes its place: a page that is opened again
     * and again while Drive can't be reached, or in a dry run, would fill the history with it. What really changed one of
     * the sides stays.
     *
     * @param entry without its book file and time
     * @return empty when the book file is gone
     */
    @Transactional
    public Optional<MoonSyncHistoryEntry> add(long bookFileId, MoonSyncHistoryEntity entry) {
        return bookFileRepository.findById(bookFileId).map(bookFile -> {
            repository.findFirstByUserIdAndBookFileIdAndKindAndDirectionOrderByIdDesc(entry.getUserId(), bookFileId, entry.getKind(), entry.getDirection())
                    .filter(last -> isRepeated(last, entry)).ifPresent(repository::delete);
            entry.setBookFile(bookFile);
            entry.setCreatedAt(Instant.now());
            return mapper.toDto(repository.save(entry));
        });
    }

    /** Percentages are left out: the database rounds them, and they follow from the positions. */
    private static boolean isRepeated(MoonSyncHistoryEntity last, MoonSyncHistoryEntity entry) {
        boolean changedSomething = entry.getResult() == MoonSyncResult.APPLIED && !entry.isDryRun();
        return !changedSomething && last.getResult() == entry.getResult() && last.getNote() == entry.getNote()
                && last.getProblem() == entry.getProblem() && last.isDryRun() == entry.isDryRun()
                && last.getMoonFileName().equals(entry.getMoonFileName())
                && Objects.equals(last.getMoonPlace(), entry.getMoonPlace())
                && Objects.equals(last.getGrimmoryPosition(), entry.getGrimmoryPosition())
                && Objects.equals(last.getIncomingPosition(), entry.getIncomingPosition());
    }

    /** Says once that a copy of a linked book in Moon+ isn't synced. Linking comes to the same result each time. */
    @Transactional
    public void addOtherCopy(long userId, long bookFileId, String moonFileName) {
        if (!repository.existsByUserIdAndBookFileIdAndKindAndMoonFileName(userId, bookFileId, MoonSyncKind.LINK, moonFileName)) {
            add(bookFileId, MoonSyncHistoryEntity.builder().userId(userId).direction(MoonSyncDirection.TO_GRIMMORY)
                    .kind(MoonSyncKind.LINK).result(MoonSyncResult.OTHER_COPY).moonFileName(moonFileName).build());
        }
    }

    /** Whether Moon+ was at a place before. What a dry run saw doesn't count, as nothing came of it. */
    @Transactional(readOnly = true)
    public boolean hasSeen(long userId, long bookFileId, String moonPlace, Instant since) {
        return repository.existsByUserIdAndBookFileIdAndMoonPlaceAndDryRunFalseAndCreatedAtGreaterThanEqual(userId, bookFileId, moonPlace, since);
    }

    /** The positions taken over from Moon+ since one was last sent there, the last one first. */
    @Transactional(readOnly = true)
    public List<MoonSyncHistoryEntity> takenOverSinceLastSent(long userId, long bookFileId, Instant since) {
        return repository.findAppliedProgress(userId, bookFileId, since).stream()
                .takeWhile(entry -> entry.getDirection() == MoonSyncDirection.TO_GRIMMORY).toList();
    }

    /** The last position of Moon+'s that was left alone. */
    @Transactional(readOnly = true)
    public Optional<MoonSyncHistoryEntry> lastSkipped(long userId, long bookFileId, Instant since) {
        return fromMoon(userId, bookFileId, since, List.of(MoonSyncResult.BACKWARDS, MoonSyncResult.STALE)).stream().findFirst().map(mapper::toDto);
    }

    /** The last position taken over from Moon+; empty if that was undone. Earlier ones aren't offered then. */
    @Transactional(readOnly = true)
    public Optional<MoonSyncHistoryEntity> lastTakenOver(long userId, long bookFileId, Instant since) {
        return fromMoon(userId, bookFileId, since, List.of(MoonSyncResult.APPLIED, MoonSyncResult.UNDONE)).stream()
                .filter(entry -> !onlyAddedCfi(entry)).findFirst().filter(entry -> entry.getResult() == MoonSyncResult.APPLIED);
    }

    /** As {@link #lastTakenOver}, for the page of the book. */
    @Transactional(readOnly = true)
    public Optional<MoonSyncHistoryEntry> undoable(long userId, long bookFileId, Instant since) {
        return lastTakenOver(userId, bookFileId, since).map(mapper::toDto);
    }

    private List<MoonSyncHistoryEntity> fromMoon(long userId, long bookFileId, Instant since, List<MoonSyncResult> results) {
        return repository.findByUserIdAndBookFileIdAndKindAndDirectionAndResultInAndDryRunFalseAndCreatedAtGreaterThanEqualOrderByIdDesc(
                userId, bookFileId, MoonSyncKind.PROGRESS, MoonSyncDirection.TO_GRIMMORY, results, since);
    }

    /** Grimmory was there already, but only knew the percentage. */
    private static boolean onlyAddedCfi(MoonSyncHistoryEntity entry) {
        return entry.getResult() == MoonSyncResult.APPLIED && entry.getGrimmoryPosition() == null && entry.getIncomingPosition() != null
                && entry.getGrimmoryPercent() != null && Math.abs(entry.getGrimmoryPercent() - entry.getIncomingPercent()) <= 0.1;
    }

    /** Every place Moon+ was sent to since then, as far as the history goes back. */
    @Transactional(readOnly = true)
    public List<String> placesSentToMoon(long userId, long bookFileId, Instant since) {
        return repository.findPlacesSentToMoon(userId, bookFileId, since);
    }

    /** @param before {@link MoonSyncHistoryPage#next} of the page before, or null for the first */
    @Transactional(readOnly = true)
    public MoonSyncHistoryPage ofBook(long userId, long bookId, Long before) {
        return toPage(repository.findByUserIdAndBookFileBookIdAndIdLessThanOrderByIdDesc(userId, bookId, orNewest(before), Limit.of(PAGE_SIZE + 1)));
    }

    /** As {@link #ofBook}, of every book. */
    @Transactional(readOnly = true)
    public MoonSyncHistoryPage ofAllBooks(long userId, Long before) {
        return toPage(repository.findByUserIdAndIdLessThanOrderByIdDesc(userId, orNewest(before), Limit.of(PAGE_SIZE + 1)));
    }

    /** @param entries one more than a page when there is another */
    private MoonSyncHistoryPage toPage(List<MoonSyncHistoryEntity> entries) {
        List<MoonSyncHistoryEntry> page = entries.stream().limit(PAGE_SIZE).map(mapper::toDto).toList();
        return new MoonSyncHistoryPage(page, entries.size() > PAGE_SIZE ? page.getLast().id() : null);
    }

    private static long orNewest(Long before) {
        return before == null ? Long.MAX_VALUE : before;
    }

    @Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)
    @Transactional
    public void prune() {
        int deleted = repository.deleteCreatedBefore(Instant.now().minus(KEEP));
        log.debug("Moon+ sync: deleted {} old entries of the history", deleted);
    }
}
