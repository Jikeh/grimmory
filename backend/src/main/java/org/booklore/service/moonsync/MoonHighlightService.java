package org.booklore.service.moonsync;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Highlights of EPUBs, with their notes: those made in Moon+ come to Grimmory, and so do changes to them. */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonHighlightService {

    /** How often Grimmory's highlights may change meanwhile, before Moon+'s are left to the next sync. */
    private static final int ATTEMPTS = 3;

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonHighlightRepository highlightRepository;
    private final AnnotationService annotationService;
    private final MoonSyncHistory history;
    private final MoonWarningService warnings;
    private final TransactionTemplate transactionTemplate;

    /** One sync at a time per book file. A lock is forgotten once nobody holds it. */
    private final LoadingCache<Long, ReentrantLock> locks = Caffeine.newBuilder().weakValues().build(_ -> new ReentrantLock());

    /** Whether a file's highlights are synced, as things are now. */
    static boolean isSynced(boolean holdsHighlights, MoonSyncSettings settings) {
        return holdsHighlights && settings.getHighlights().isToGrimmory();
    }

    static boolean isSynced(MoonLinkedFile link, MoonSyncSettings settings) {
        return isSynced(link.holdsHighlights(), settings);
    }

    /**
     * Brings the highlights to Grimmory that are new or changed in Moon+. Not when the sync of the file's progress right before
     * found that Moon+'s folder can't be used: that says it all.
     *
     * @param before what came of that
     * @return that, and what was done now
     */
    List<MoonSyncHistoryEntry> pullAfter(List<MoonSyncHistoryEntry> before, MoonLinkedFile link, MoonSyncSettings settings) {
        return MoonWarningService.folderProblem(before).isPresent() ? before : Stream.concat(before.stream(), pull(link, settings).stream()).toList();
    }

    /** @return what was done or decided; empty when Moon+ has nothing new */
    List<MoonSyncHistoryEntry> pull(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!isSynced(link, settings)) {
            return List.of();
        }
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            Pull pull = new Pull(link, settings);
            List<MoonSyncHistoryEntry> entries = run(pull).stream().toList();
            warnings.settle(link, () -> whatIsWrong(entries, pull.sawFolder));
            return entries;
        } finally {
            lock.unlock();
        }
    }

    private Optional<MoonSyncHistoryEntry> run(Pull pull) {
        try {
            return pull.run();
        } catch (MoonStoreException e) {
            log.warn("Moon+ sync: can't read the highlights of '{}' ({}): {}", pull.link.moonFileName(), e.getProblem(), e.getMessage());
            return history.add(pull.link.bookFileId(), pull.entry(MoonSyncResult.FAILED).problem(e.getProblem()).build());
        } catch (MoonFormatException e) {
            log.warn("Moon+ sync: the highlight file of '{}' can't be understood: {}", pull.link.moonFileName(), e.getMessage());
            return history.add(pull.link.bookFileId(), pull.entry(MoonSyncResult.UNREADABLE).build());
        } catch (RuntimeException e) {
            log.error("Moon+ sync: bringing the highlights of '{}' to Grimmory failed", pull.link.moonFileName(), e);
            return history.add(pull.link.bookFileId(), pull.entry(MoonSyncResult.FAILED).build());
        }
    }

    private static Map<MoonWarningKind, Optional<Cause>> whatIsWrong(List<MoonSyncHistoryEntry> entries, boolean sawFolder) {
        Map<MoonWarningKind, Optional<Cause>> found = new EnumMap<>(MoonWarningKind.class);
        found.put(MoonWarningKind.HIGHLIGHTS_FAILED, entries.stream().filter(entry -> entry.result().isFailure()).findFirst().map(Cause::of));
        Optional<Cause> folder = MoonWarningService.folderProblem(entries).map(problem -> new Cause(null, problem));
        if (folder.isPresent() || sawFolder) {
            found.put(MoonWarningKind.FOLDER_UNAVAILABLE, folder);
        }
        return found;
    }

    /**
     * Grimmory's highlights in the book, and what is known of those that Moon+ has, too.
     *
     * @param elsewhere what is known of highlights in another book, which the file was in before
     */
    private record Here(List<Annotation> annotations, List<MoonHighlightEntity> known, List<MoonHighlightEntity> elsewhere) {
    }

    /**
     * @param done  false when Grimmory's highlights have changed since the plan was made, so another one is needed
     * @param entry of the history, if there is anything to say
     */
    private record Outcome(boolean done, Optional<MoonSyncHistoryEntry> entry) {

        static final Outcome NOTHING_TO_DO = new Outcome(true, Optional.empty());
        static final Outcome OUTDATED = new Outcome(false, Optional.empty());
    }

    /** One look at Moon+'s highlight file of one book file. */
    @RequiredArgsConstructor
    private final class Pull {

        private final MoonLinkedFile link;
        private final MoonSyncSettings settings;
        /** Moon+'s folder answered. */
        private boolean sawFolder;
        /** Read when it is needed first. */
        private @Nullable MoonCfiConverter book;

        Optional<MoonSyncHistoryEntry> run() {
            MoonStore store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
            MoonFile file = store.find(MoonFile.notesName(link.moonFileName())).orElse(null);
            sawFolder = true;
            if (file == null || isLastSeen(file)) {
                return Optional.empty();
            }
            List<MoonAnnotationRecord> records = store.read(file.name()).map(content -> MoonAnnotationFile.parse(content).records()).orElse(null);
            return records == null ? Optional.empty() : bringOver(file, records);
        }

        private boolean isLastSeen(MoonFile file) {
            return matchRepository.findById(link.matchId()).filter(match -> file.md5().equals(match.getHighlightsMd5())
                    && Long.valueOf(link.bookId()).equals(match.getHighlightsBookId())).isPresent();
        }

        /** Works it out outside a transaction, as that reads the book, and again if someone changed a highlight in Grimmory in the meantime. */
        private Optional<MoonSyncHistoryEntry> bringOver(MoonFile file, List<MoonAnnotationRecord> records) {
            for (int attempt = 1; ; attempt++) {
                Here here = transactionTemplate.execute(_ -> look());
                MoonHighlightPlan plan = MoonHighlightPlan.of(link.bookId(), records, here.known(), here.annotations(), () -> book(records),
                        (highlight, annotation) -> isNewer(file, highlight, annotation));
                try {
                    Outcome commit = transactionTemplate.execute(_ -> commit(file, plan, here));
                    if (commit.done()) {
                        return commit.entry();
                    }
                } catch (ConcurrencyFailureException | DataIntegrityViolationException e) {
                    if (attempt == ATTEMPTS) {
                        throw e;
                    }
                    log.debug("Moon+ sync: Grimmory's highlights changed while those of '{}' were brought over", link.moonFileName(), e);
                }
                if (attempt == ATTEMPTS) {
                    log.debug("Moon+ sync: left the highlights of '{}' to the next sync, as Grimmory's keep changing", link.moonFileName());
                    return Optional.empty();
                }
            }
        }

        private Here look() {
            List<Annotation> annotations = annotationService.getAnnotationsForBook(link.userId(), link.bookId());
            Set<Long> inBook = annotations.stream().map(Annotation::getId).collect(Collectors.toSet());
            Map<Boolean, List<MoonHighlightEntity>> known = highlightRepository.findByMatchId(link.matchId()).stream()
                    .collect(Collectors.partitioningBy(one -> inBook.contains(one.getAnnotationId())));
            return new Here(annotations, known.get(true), known.get(false));
        }

        private MoonCfiConverter book(List<MoonAnnotationRecord> records) {
            if (book == null) {
                book = link.readBook(records);
            }
            return book;
        }

        /**
         * Moon+ gives a highlight the time of its last change ({@code BookDb.insertNote}). By a phone whose clock is ahead, that can be
         * later than the file. The database keeps Grimmory's in seconds.
         */
        private static boolean isNewer(MoonFile file, MoonAnnotationRecord highlight, Annotation annotation) {
            Instant changedThere = Instant.ofEpochMilli(highlight.time());
            boolean isKnown = highlight.time() > 0 && changedThere.isBefore(file.modifiedAt());
            Instant changedHere = annotation.getUpdatedAt().atZone(ZoneId.systemDefault()).toInstant();
            return changedHere.isBefore((isKnown ? changedThere : file.modifiedAt()).truncatedTo(ChronoUnit.SECONDS));
        }

        private Outcome commit(MoonFile file, MoonHighlightPlan plan, Here before) {
            if (matchRepository.findById(link.matchId()).filter(match -> match.getMoonFileName().equals(link.moonFileName())).isEmpty()) {
                return Outcome.NOTHING_TO_DO;
            }
            if (!look().equals(before)) {
                return Outcome.OUTDATED;
            }
            if (!settings.getRunning().isDryRun()) {
                highlightRepository.deleteAllInBatch(before.elsewhere());
                plan.steps().forEach(this::take);
                matchRepository.setHighlightsSeen(link.matchId(), link.moonFileName(), file.md5(), link.bookId());
            }
            MoonHighlightChanges changes = plan.changes();
            return new Outcome(true, result(changes).flatMap(result -> history.add(link.bookFileId(),
                    entry(result).highlights(changes).note(plan.isExact() ? null : MoonSyncNote.INEXACT).build())));
        }

        private void take(MoonHighlightPlan.Step step) {
            Long annotationId = step.annotation();
            if (step.toMake() != null) {
                annotationId = annotationService.createAnnotation(link.userId(), step.toMake()).getId();
            }
            if (step.toChange() != null) {
                MoonHighlightContent content = step.toChange();
                annotationService.updateAnnotation(link.userId(), annotationId,
                        UpdateAnnotationRequest.builder().color(content.color()).style(content.style()).note(content.note()).build());
            }
            MoonHighlightEntity known = step.known() == null ? new MoonHighlightEntity() : step.known();
            known.setMatchId(link.matchId());
            known.setAnnotationId(annotationId);
            step.key().putInto(known);
            known.setLookHash(step.inMoon().lookHash());
            known.setNoteHash(step.inMoon().noteHash());
            highlightRepository.save(known);
        }

        /** Empty for nothing to say, as when Moon+ only has another bookmark. */
        private static Optional<MoonSyncResult> result(MoonHighlightChanges changes) {
            if (changes.added() + changes.changed() + changes.replaced() > 0) {
                return Optional.of(MoonSyncResult.APPLIED);
            }
            if (changes.kept() > 0) {
                return Optional.of(MoonSyncResult.GRIMMORY_NEWER);
            }
            if (changes.paired() > 0) {
                return Optional.of(MoonSyncResult.ALREADY_THERE);
            }
            return changes.leftOut() > 0 ? Optional.of(MoonSyncResult.UNRESOLVABLE) : Optional.empty();
        }

        MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(MoonSyncResult result) {
            return MoonSyncHistoryEntity.builder().userId(link.userId()).direction(MoonSyncDirection.TO_GRIMMORY).kind(MoonSyncKind.HIGHLIGHTS)
                    .result(result).moonFileName(link.moonFileName()).dryRun(settings.getRunning().isDryRun());
        }
    }
}
