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
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** What Moon+ sync did, per book file, for 90 days. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MoonSyncHistory {

    static final Duration KEEP = Duration.ofDays(90);
    private static final int PAGE_SIZE = 50;
    private static final List<MoonSyncResult> LEFT_ALONE = Arrays.stream(MoonSyncResult.values()).filter(MoonSyncResult::isLeftAlone).toList();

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
                && Objects.equals(last.getIncomingPosition(), entry.getIncomingPosition())
                && Objects.equals(last.getHighlights(), entry.getHighlights());
    }

    /** Says once that a copy of a linked book in Moon+ isn't synced. Linking comes to the same result each time. */
    @Transactional
    public void addOtherCopy(long userId, long bookFileId, String moonFileName) {
        if (!repository.existsByUserIdAndBookFileIdAndKindAndMoonFileName(userId, bookFileId, MoonSyncKind.LINK, moonFileName)) {
            add(bookFileId, MoonSyncHistoryEntity.builder().userId(userId).direction(MoonSyncDirection.TO_GRIMMORY)
                    .kind(MoonSyncKind.LINK).result(MoonSyncResult.OTHER_COPY).moonFileName(moonFileName).build());
        }
    }

    /** Whether Moon+ was at a place before, since the file was linked, as all that follow. What a dry run saw doesn't count, as nothing came of it. */
    @Transactional(readOnly = true)
    public boolean hasSeen(MoonLinkedFile link, String moonPlace) {
        return repository.existsByUserIdAndBookFileIdAndMoonPlaceAndDryRunFalseAndCreatedAtGreaterThanEqual(
                link.userId(), link.bookFileId(), moonPlace, link.matchedAt());
    }

    /** The positions taken over from Moon+ since one was last sent there, the last one first. */
    @Transactional(readOnly = true)
    public List<MoonSyncHistoryEntity> takenOverSinceLastSent(MoonLinkedFile link) {
        return repository.findAppliedProgress(link.userId(), link.bookFileId(), link.matchedAt()).stream()
                .takeWhile(entry -> entry.getDirection() == MoonSyncDirection.TO_GRIMMORY).toList();
    }

    /** The last time that a place of Moon+'s was left alone. */
    @Transactional(readOnly = true)
    public Optional<MoonSyncHistoryEntity> lastSkipped(MoonLinkedFile link, String moonPlace) {
        return progressFromMoon(link, LEFT_ALONE).stream()
                .filter(entry -> moonPlace.equals(entry.getMoonPlace())).findFirst();
    }

    /** Whether nothing was taken over, undone or kept since a place of Moon+'s was left alone. */
    @Transactional(readOnly = true)
    public boolean wasLastLeftAlone(MoonLinkedFile link) {
        List<MoonSyncResult> results = Stream.concat(LEFT_ALONE.stream(), Stream.of(MoonSyncResult.APPLIED, MoonSyncResult.UNDONE, MoonSyncResult.KEPT)).toList();
        return progressFromMoon(link, results)
                .stream().findFirst().filter(entry -> entry.getResult().isLeftAlone()).isPresent();
    }

    private List<MoonSyncHistoryEntity> progressFromMoon(MoonLinkedFile link, List<MoonSyncResult> results) {
        return repository.findProgressFromMoon(link.userId(), link.bookFileId(), link.matchedAt(), results);
    }

    MoonSyncHistoryEntry toDto(MoonSyncHistoryEntity entry) {
        return mapper.toDto(entry);
    }

    /** The last position taken over from Moon+; empty if that was undone. Earlier ones aren't offered then. */
    @Transactional(readOnly = true)
    public Optional<MoonSyncHistoryEntity> lastTakenOver(MoonLinkedFile link) {
        return progressFromMoon(link, List.of(MoonSyncResult.APPLIED, MoonSyncResult.UNDONE)).stream()
                .filter(entry -> !onlyAddedCfi(entry)).findFirst().filter(entry -> entry.getResult() == MoonSyncResult.APPLIED);
    }

    /** Whether it was an undo that last brought Grimmory away from a place, and not a position of Moon+'s after someone had read there again. */
    @Transactional(readOnly = true)
    public boolean wasLeftByUndo(MoonLinkedFile link, String grimmoryPosition) {
        return progressFromMoon(link, List.of(MoonSyncResult.APPLIED, MoonSyncResult.UNDONE)).stream()
                .filter(entry -> grimmoryPosition.equals(entry.getGrimmoryPosition())).findFirst()
                .filter(entry -> entry.getResult() == MoonSyncResult.UNDONE).isPresent();
    }

    /** Grimmory was there already, but only knew the percentage. */
    private static boolean onlyAddedCfi(MoonSyncHistoryEntity entry) {
        return entry.getResult() == MoonSyncResult.APPLIED && entry.getGrimmoryPosition() == null && entry.getIncomingPosition() != null
                && entry.getGrimmoryPercent() != null && PlaceComparison.isSamePercent(entry.getGrimmoryPercent(), entry.getIncomingPercent());
    }

    /** Every place Moon+ was sent to, as far as the history goes back. */
    @Transactional(readOnly = true)
    public List<String> placesSentToMoon(MoonLinkedFile link) {
        return repository.findPlacesSentToMoon(link.userId(), link.bookFileId(), link.matchedAt());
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
