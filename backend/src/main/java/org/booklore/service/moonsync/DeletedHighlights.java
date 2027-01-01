package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.APIException;
import org.booklore.exception.ApiError;
import org.booklore.mapper.MoonDeletedHighlightMapper;
import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.repository.MoonDeletedHighlightRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.book.PdfAnnotationService;
import org.booklore.service.event.HighlightDeletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Highlights that were deleted on one side: until they are gone from the other one, too, and for 30 days after that, to bring them back. */
@Slf4j
@Service
@RequiredArgsConstructor
class DeletedHighlights {

    static final Duration KEEP = Duration.ofDays(30);
    /** As the columns for the text and the note. */
    private static final int LONGEST = 5000;

    private final MoonDeletedHighlightRepository repository;
    private final MoonHighlightRepository highlightRepository;
    private final AnnotationService annotationService;
    private final PdfAnnotationService pdfAnnotationService;
    private final ObjectMapper objectMapper;
    private final AppSettingService appSettingService;
    private final MoonDeletedHighlightMapper mapper;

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
                .forEach(known -> add(deletedHere(known.getMatchId(), MoonHighlightKey.of(known), known.isMadeHere(), highlight)));
    }

    /** One that someone deletes while it is on its way to Moon+: nothing was known of it yet. */
    @Transactional
    public void addDeletedOnTheWay(long matchId, MoonHighlightKey key, Annotation highlight) {
        add(deletedHere(matchId, key, true, highlight));
    }

    /** Not kept yet: {@link #add} does that. */
    static MoonDeletedHighlightEntity deletedHere(long matchId, MoonHighlightKey key, boolean madeHere, Annotation highlight) {
        MoonDeletedHighlightEntity deleted = of(matchId, key, madeHere, highlight, MoonSyncDirection.TO_MOON);
        deleted.setAwaitsPhone(true);
        return deleted;
    }

    @Transactional
    public void add(MoonDeletedHighlightEntity deleted) {
        forget(deleted.getMatchId(), MoonHighlightKey.of(deleted));
        repository.save(deleted);
    }

    /** Those that the phone may still have. Also of the book that the file was in before: they don't come to the new one either. */
    @Transactional(readOnly = true)
    public List<MoonDeletedHighlightEntity> awaitingPhone(MoonLinkedFile link) {
        return repository.findByMatchIdAndAwaitsPhoneTrue(link.matchId());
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

    /** One of a PDF that was deleted here with that. */
    @Transactional
    public void addOfPdf(MoonPdfHighlightEntity known, PdfReaderHighlight highlight, long userId) {
        MoonHighlightKey key = keyOf(known);
        forget(known.getMatchId(), key);
        Instant now = Instant.now();
        repository.save(MoonDeletedHighlightEntity.builder().userId(userId).bookId(known.getBookId()).matchId(known.getMatchId()).direction(MoonSyncDirection.TO_GRIMMORY)
                .deletedAt(now).syncedAt(now).chapter(key.chapter()).split(key.split()).position(key.position()).textHash(key.textHash())
                .cfi("").text(LeftOutHighlights.start(highlight.text() == null ? "" : highlight.text(), LONGEST)).color(highlight.content().color()).style(highlight.content().style())
                .note(highlight.content().note().isEmpty() ? null : LeftOutHighlights.start(highlight.content().note(), LONGEST))
                .pdfAnnotation(objectMapper.writeValueAsString(highlight.item())).build());
    }

    /** Both sides have one of a PDF again. */
    @Transactional
    public void forgetOfPdf(MoonPdfHighlightEntity known) {
        forget(known.getMatchId(), keyOf(known));
    }

    private static MoonHighlightKey keyOf(MoonPdfHighlightEntity known) {
        return new MoonHighlightKey(known.getFirstChar(), known.getLastChar(), known.getPage(), known.getTextHash());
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
                .map(one -> mapper.toDto(one, one.getSyncedAt().plus(KEEP))).toList());
    }

    /** Makes it anew in Grimmory. For Moon+ it is a new one, too: the next sync of the highlights sends it. */
    @Transactional
    public void restore(long userId, long bookId, long id) {
        MoonDeletedHighlightEntity deleted = repository.findByIdAndUserIdAndBookIdAndSyncedAtAfter(id, userId, bookId, oldest())
                .orElseThrow(() -> ApiError.GENERIC_NOT_FOUND.createException("This highlight can't be brought back any more"));
        if (deleted.getPdfAnnotation() == null) {
            annotationService.createAnnotation(userId, mapper.toRequest(deleted));
        } else {
            restoreInPdf(userId, bookId, objectMapper.readTree(deleted.getPdfAnnotation()));
        }
        repository.delete(deleted);
    }

    private void restoreInPdf(long userId, long bookId, JsonNode stored) {
        PdfReaderHighlight highlight = PdfReaderHighlight.of(stored).orElseThrow();
        boolean isThere = pdfAnnotationService.annotationsOf(userId, bookId).orElse(List.of()).stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).anyMatch(highlight::isOnSameWords);
        if (isThere) {
            throw new APIException("There is a highlight at this place already", HttpStatus.CONFLICT);
        }
        // As of now, so that it is newer than Moon+'s record of its deletion.
        pdfAnnotationService.changeAnnotations(userId, bookId, new PdfAnnotationChanges(List.of(highlight.with(highlight.content(), Instant.now())), null, null));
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
