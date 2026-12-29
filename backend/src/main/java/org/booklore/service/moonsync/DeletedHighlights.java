package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.repository.MoonDeletedHighlightRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.event.HighlightDeletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Highlights that were deleted on one side: until they are gone from the other one, too, and for 30 days after that, to bring them back. */
@Slf4j
@Service
@RequiredArgsConstructor
class DeletedHighlights {

    static final Duration KEEP = Duration.ofDays(30);

    private final MoonDeletedHighlightRepository repository;
    private final MoonHighlightRepository highlightRepository;
    private final AnnotationService annotationService;
    private final AppSettingService appSettingService;

    // ---- Deleted here ----

    /**
     * What Moon+ calls it goes with the highlight, so it is written down before. Also while deletions aren't synced: it stays deleted here then. But not
     * while Moon+ sync is off, or for anyone else.
     */
    @EventListener
    @Transactional
    public void onDeleted(HighlightDeletedEvent event) {
        Annotation highlight = event.highlight();
        MoonSyncSettings settings = appSettingService.getAppSettings().getMoonSyncSettings();
        if (!MoonBookLinkService.isActive(settings) || !Objects.equals(highlight.getUserId(), settings.getConnection().getLinkedUserId())) {
            return;
        }
        highlightRepository.findByAnnotationId(highlight.getId())
                .forEach(known -> addDeletedHere(known.getMatchId(), MoonHighlightKey.of(known), known.isMadeHere(), highlight));
    }

    /** One that someone deletes while it is on its way to Moon+: nothing was known of it yet. */
    @Transactional
    public void addDeletedOnTheWay(long matchId, MoonHighlightKey key, Annotation highlight) {
        addDeletedHere(matchId, key, true, highlight);
    }

    private void addDeletedHere(long matchId, MoonHighlightKey key, boolean madeHere, Annotation highlight) {
        forget(matchId, key);
        MoonDeletedHighlightEntity deleted = of(matchId, key, madeHere, highlight, MoonSyncDirection.TO_MOON);
        deleted.setAwaitsPhone(true);
        repository.save(deleted);
    }

    /** Those that the phone may still have. */
    @Transactional(readOnly = true)
    public List<MoonDeletedHighlightEntity> awaitingPhone(MoonLinkedFile link) {
        return repository.findByMatchIdAndBookIdAndAwaitsPhoneTrue(link.matchId(), link.bookId());
    }

    /** Moon+'s file says now that it is deleted. */
    @Transactional
    public void setSent(MoonDeletedHighlightEntity deleted) {
        repository.setSynced(deleted.getId(), Instant.now());
    }

    /** The phone doesn't have it any more. When Grimmory never had to say so, it was deleted on both sides, and there is nothing to bring back. */
    @Transactional
    public void setGoneFromPhone(MoonDeletedHighlightEntity deleted) {
        repository.findById(deleted.getId()).ifPresent(one -> {
            one.setAwaitsPhone(false);
            if (one.getSyncedAt() == null) {
                repository.delete(one);
            }
        });
    }

    // ---- Deleted in Moon+ ----

    /** Deletes it here, too. */
    @Transactional
    public void deleteHere(MoonHighlightEntity known, Annotation highlight) {
        MoonHighlightKey key = MoonHighlightKey.of(known);
        forget(known.getMatchId(), key);
        MoonDeletedHighlightEntity deleted = of(known.getMatchId(), key, known.isMadeHere(), highlight, MoonSyncDirection.TO_GRIMMORY);
        deleted.setSyncedAt(deleted.getDeletedAt());
        repository.save(deleted);
        annotationService.deleteAnnotation(highlight.getUserId(), highlight.getId());
    }

    // ---- Back again ----

    /**
     * Both sides have it again, so there is nothing to delete or to bring back.
     *
     * @return whether Grimmory had added it to Moon+'s file, as far as that is still known
     */
    @Transactional
    public boolean forget(long matchId, MoonHighlightKey key) {
        List<MoonDeletedHighlightEntity> deleted = repository.findByMatchIdAndChapterAndSplitAndPositionAndTextHash(matchId, key.chapter(), key.split(), key.position(), key.textHash());
        repository.deleteAll(deleted);
        return deleted.stream().anyMatch(one -> one.isAwaitsPhone() && one.isMadeHere());
    }

    /** The book is linked to another of Moon+'s files now. */
    @Transactional
    public void detachFromMatch(long matchId) {
        repository.detachFromMatch(matchId);
    }

    @Transactional(readOnly = true)
    public MoonDeletedHighlights recent(long userId, long bookId, boolean restorable) {
        return new MoonDeletedHighlights(restorable, repository.findByUserIdAndBookIdAndSyncedAtAfterOrderBySyncedAtDescIdDesc(userId, bookId, oldest()).stream()
                .map(one -> new MoonDeletedHighlights.Highlight(one.getId(), one.getDirection(), one.getText(), one.getColor(), one.getStyle(), one.getNote(),
                        one.getChapterTitle(), one.getSyncedAt(), one.getSyncedAt().plus(KEEP))).toList());
    }

    /** Makes it anew in Grimmory. For Moon+ it is a new one, too: the next sync of the highlights sends it. */
    @Transactional
    public void restore(long userId, long bookId, long id) {
        MoonDeletedHighlightEntity deleted = repository.findByIdAndUserIdAndBookIdAndSyncedAtAfter(id, userId, bookId, oldest())
                .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("This highlight can't be brought back any more"));
        annotationService.createAnnotation(userId, CreateAnnotationRequest.builder().bookId(bookId).cfi(deleted.getCfi()).text(deleted.getText())
                .color(deleted.getColor()).style(deleted.getStyle()).note(deleted.getNote()).chapterTitle(deleted.getChapterTitle()).build());
        repository.delete(deleted);
    }

    @Scheduled(fixedDelay = 24, timeUnit = TimeUnit.HOURS)
    @Transactional
    public void prune() {
        int deleted = repository.deleteOlderThan(oldest());
        log.debug("Moon+ sync: forgot {} deleted highlights", deleted);
    }

    private static Instant oldest() {
        return Instant.now().minus(KEEP);
    }

    private static MoonDeletedHighlightEntity of(long matchId, MoonHighlightKey key, boolean madeHere, Annotation highlight, MoonSyncDirection direction) {
        return MoonDeletedHighlightEntity.builder().userId(highlight.getUserId()).bookId(highlight.getBookId()).matchId(matchId).direction(direction)
                .deletedAt(Instant.now()).chapter(key.chapter()).split(key.split()).position(key.position()).textHash(key.textHash()).madeHere(madeHere)
                .cfi(highlight.getCfi()).text(highlight.getText()).color(highlight.getColor()).style(highlight.getStyle()).note(highlight.getNote())
                .chapterTitle(highlight.getChapterTitle()).build();
    }
}
