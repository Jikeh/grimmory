package org.booklore.service.moonsync;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.repository.MoonSyncStateRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.moonsync.MoonHighlightPlan.Source.Writer;
import org.booklore.service.moonsync.MoonHighlightSending.BookOnPhone;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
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
import org.springframework.util.DigestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Highlights of EPUBs, with their notes: those made in Moon+ come to Grimmory, those made in Grimmory go to Moon+, and so do changes
 * to them, each way behind a switch of its own. Two more switches do the same for deleting them, and one lets Grimmory make Moon+'s file.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonHighlightService {

    /** How often a side may change meanwhile, before the highlights are left to the next sync. */
    private static final int ATTEMPTS = 3;
    private static final Optional<MoonSyncHistoryEntry> NO_ENTRY = Optional.empty();
    /** The checksum of no file. */
    private static final String NO_FILE = "";

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonHighlightRepository highlightRepository;
    private final DeletedHighlights deletedHighlights;
    private final PhoneHighlights phoneHighlights;
    private final MoonMadeFiles madeFiles;
    private final MoonDownloads downloads;
    private final MoonBookLinkService linkService;
    private final MoonSyncStateRepository stateRepository;
    private final AnnotationService annotationService;
    private final MoonSyncHistory history;
    private final MoonWarningService warnings;
    private final TransactionTemplate transactionTemplate;

    /** One sync at a time per book file. A lock is forgotten once nobody holds it. */
    private final LoadingCache<Long, ReentrantLock> locks = Caffeine.newBuilder().weakValues().build(_ -> new ReentrantLock());

    /** Whether a file's highlights are synced, either way, as things are now. */
    static boolean isSynced(boolean holdsHighlights, MoonSyncSettings settings) {
        return holdsHighlights && (settings.getHighlights().isToGrimmory() || settings.getHighlights().isToMoon());
    }

    static boolean isSynced(MoonLinkedFile link, MoonSyncSettings settings) {
        return isSynced(link.holdsHighlights(), settings);
    }

    /** Whether Grimmory's highlights in a file are sent to Moon+, as things are now. */
    static boolean isSent(boolean holdsHighlights, MoonSyncSettings settings) {
        return holdsHighlights && settings.getHighlights().isToMoon();
    }

    /** Whether Moon+'s highlight file is made for a book that has none: only if highlights are sent there. */
    static boolean makesFiles(MoonSyncSettings settings) {
        return settings.getHighlights().isToMoon() && settings.getHighlights().isCreateMoonFiles();
    }

    /** Whether a book that Moon+ has no highlight file of may get one, as things are now. */
    static boolean mayMakeFile(boolean holdsHighlights, MoonSyncSettings settings) {
        return holdsHighlights && makesFiles(settings) && !settings.getRunning().isDryRun();
    }

    /** Whether a file has highlights to start it in Moon+ with. */
    boolean isToBeStarted(MoonLinkedFile file, MoonSyncSettings settings) {
        return mayMakeFile(file.holdsHighlights(), settings) && !annotationService.getAnnotationsForBook(file.userId(), file.bookId()).isEmpty();
    }

    /** {@link MoonBookLinkService#filesToStartAnew}, of those that have highlights to go there. */
    List<MoonLinkedFile> filesToStartAnew(long bookId, MoonSyncSettings settings) {
        return linkService.filesToStartAnew(bookId, settings).stream().filter(file -> isToBeStarted(file, settings)).toList();
    }

    /**
     * Before a sync of a book that was started under a name that the phone doesn't have: links it to the one that it was downloaded under, or would be now. That only
     * links it. As long as it couldn't be, as when Moon+'s folder can't be listed, no highlight file is made for it.
     */
    void linkToNameOnPhone(long bookId, MoonSyncSettings settings) {
        for (MoonLinkedFile file : filesToStartAnew(bookId, settings)) {
            try {
                linkService.link(file, settings);
            } catch (MoonStoreException e) {
                log.warn("Moon+ sync: can't link '{}' yet ({}): {}", file.moonFileName(), e.getProblem(), e.getMessage());
            }
        }
    }

    /** Whether what is deleted in Moon+ is deleted here: only if changes to highlights come here, too. */
    static boolean deletesHere(MoonSyncSettings settings) {
        return settings.getHighlights().isToGrimmory() && settings.getHighlights().isDeleteInGrimmory();
    }

    /** The same the other way. */
    static boolean deletesInMoon(MoonSyncSettings settings) {
        return settings.getHighlights().isToMoon() && settings.getHighlights().isDeleteInMoon();
    }

    /**
     * {@link #sync}, unless the sync of the file's progress right before found that Moon+'s folder can't be used: that says it all.
     *
     * @param before what came of that
     * @return that, and what was done now
     */
    List<MoonSyncHistoryEntry> syncAfter(List<MoonSyncHistoryEntry> before, MoonLinkedFile link, MoonSyncSettings settings) {
        return MoonWarningService.folderProblem(before).isPresent() ? before : Stream.concat(before.stream(), sync(link, settings).stream()).toList();
    }

    /**
     * Brings the highlights to Grimmory that are new or changed in Moon+, and then sends those to Moon+ that are in Grimmory. What was deleted on one
     * side is deleted on the other. Unlike a position, a highlight doesn't come from only opening the book, so there is no sync that only looks at Moon+.
     *
     * @return what was done or decided, in that order; empty when neither side has anything new
     */
    List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!isSynced(link, settings)) {
            return List.of();
        }
        ReentrantLock lock = locks.get(link.bookFileId());
        lock.lock();
        try {
            Sync sync = new Sync(link, settings);
            sync.run();
            warnings.settle(link, sync::whatIsWrong);
            return sync.entries;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Grimmory's highlights in the book, and what is known of those that Moon+ has, too.
     *
     * @param deleted   those that were deleted here, and that the phone may still have
     * @param elsewhere what is known of highlights in another book, which the file was in before
     */
    private record Here(List<Annotation> annotations, List<MoonHighlightEntity> known, List<MoonDeletedHighlightEntity> deleted, List<MoonHighlightEntity> elsewhere) {
    }

    /**
     * What is left to do once Moon+'s side is settled, by a plan that is carried out.
     */
    private record Settled(Here here, MoonHighlightPlan plan) {
    }

    /**
     * @param here    with those that turned out to be deleted here
     * @param unnoted these, which are to be kept
     */
    private record Planned(Here here, List<MoonDeletedHighlightEntity> unnoted, MoonHighlightPlan plan) {
    }

    /** @param entry of the history, if there is anything to say */
    private record Commit(End end, Optional<MoonSyncHistoryEntry> entry) {

        enum End {
            DONE,
            /** Grimmory's highlights have changed since the plan was made, so another one is needed. */
            OUTDATED,
            /** The file is linked to another one of Moon+'s by now, or to none. */
            UNLINKED
        }

        static final Commit OUTDATED = new Commit(End.OUTDATED, Optional.empty());
        static final Commit UNLINKED = new Commit(End.UNLINKED, Optional.empty());
    }

    /** One sync of the highlights of one book file. */
    private final class Sync {

        private final MoonLinkedFile link;
        private final MoonSyncSettings settings;
        private final boolean dryRun;
        private final boolean takesOver;
        private final boolean sends;
        /** By the settings and the format. A dry run only says so. */
        private final boolean makesFile;
        private final boolean deletesHere;
        private final boolean deletesInMoon;
        private final List<MoonSyncHistoryEntry> entries = new ArrayList<>();
        /** About sending, as far as this sync could tell. */
        private final Map<MoonWarningKind, Optional<Cause>> found = new EnumMap<>(MoonWarningKind.class);
        /** Of what is being done right now. */
        private MoonSyncDirection direction;
        /** Moon+'s folder answered. */
        private boolean sawFolder;
        /** By the download, or by Moon+ itself. */
        private Optional<SizeOnPhone> sizeOnPhone = Optional.empty();
        /** Whether the highlight file has no notes of Moon+'s, or only deleted ones, so that it doesn't say which highlights the phone has. */
        private boolean hasOnlyOurNotes;
        /** Whether Grimmory wrote the highlight file last, so that it doesn't show what the phone has of what was sent. */
        private boolean isLastWrittenHere;
        /** Whether there is no highlight file, and none may be made now: someone deleted it, or the position file, or the book is to get another name first. */
        private boolean isHeldBack;
        /** The checksum of the highlight file, as it was found. */
        private String notesMd5 = NO_FILE;
        /** Read when it is needed first, and anew for another highlight file. */
        private @Nullable MoonCfiConverter book;

        Sync(MoonLinkedFile link, MoonSyncSettings settings) {
            this.link = link;
            this.settings = settings;
            this.dryRun = settings.getRunning().isDryRun();
            this.takesOver = settings.getHighlights().isToGrimmory();
            this.sends = isSent(link.holdsHighlights(), settings);
            this.makesFile = link.holdsHighlights() && makesFiles(settings);
            this.deletesHere = deletesHere(settings);
            this.deletesInMoon = deletesInMoon(settings);
            this.direction = firstDirection();
        }

        private MoonSyncDirection firstDirection() {
            return takesOver ? MoonSyncDirection.TO_GRIMMORY : MoonSyncDirection.TO_MOON;
        }

        void run() {
            try {
                for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
                    direction = firstDirection();
                    if (syncOnce()) {
                        return;
                    }
                }
                log.debug("Moon+ sync: left the highlights of '{}' to the next sync, as Moon+'s keep changing", link.moonFileName());
            } catch (MoonStoreException e) {
                log.warn("Moon+ sync: can't sync the highlights of '{}' {} ({}): {}", link.moonFileName(), direction, e.getProblem(), e.getMessage());
                addToHistory(entry(MoonSyncResult.FAILED).problem(e.getProblem())).ifPresent(entries::add);
            } catch (MoonFormatException e) {
                log.warn("Moon+ sync: the highlight file of '{}' can't be understood: {}", link.moonFileName(), e.getMessage());
                addToHistory(entry(MoonSyncResult.UNREADABLE)).ifPresent(entries::add);
            } catch (RuntimeException e) {
                log.error("Moon+ sync: syncing the highlights of '{}' {} failed", link.moonFileName(), direction, e);
                addToHistory(entry(MoonSyncResult.FAILED)).ifPresent(entries::add);
            }
        }

        /** @return false when Moon+ has changed its file before Grimmory could write to it, or made it */
        private boolean syncOnce() {
            MoonStore store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
            MoonFile file = store.find(MoonFile.notesName(link.moonFileName())).orElse(null);
            sawFolder = true;
            MoonBookMatchEntity match = matchRepository.findById(link.matchId()).orElse(null);
            if (match == null) {
                return true;
            }
            notesMd5 = file == null ? NO_FILE : file.md5();
            book = null;
            hasOnlyOurNotes = file != null && madeFiles.isAsMade(link, file);
            boolean hasNews = file != null && hasNews(file, match);
            Here here = readHere();
            // What the match has only goes back as far as the link does.
            boolean isWrittenForLink = file != null && (file.md5().equals(match.getHighlightsWrittenMd5()) || file.md5().equals(match.getHighlightsWritingMd5()));
            isLastWrittenHere = hasOnlyOurNotes || isWrittenForLink;
            boolean isOnlyOfThisBook = hasOnlyOurNotes && isWrittenForLink && Long.valueOf(link.bookId()).equals(match.getHighlightsBookId());
            Writer writer = isOnlyOfThisBook ? Writer.ONLY_GRIMMORY : isLastWrittenHere ? Writer.GRIMMORY : Writer.MOON;
            boolean isWanted = file == null && makesFile && !here.annotations().isEmpty();
            isHeldBack = isWanted && (wasFileDeleted(store, match, here) || linkService.isToBeLinkedAnew(link, settings));
            sizeOnPhone = SizeOnPhone.latest(downloads.sizeOf(link),
                    Optional.ofNullable(match.getPhoneSize()).map(size -> new SizeOnPhone(size, match.getPhoneSizeAt())));
            boolean hasUnsent = sends && !sentHash(file, here).equals(match.getHighlightsSentHash());
            // What was deleted in Moon+ before that was synced.
            boolean hasOldDeletions = file != null && deletesHere && !match.isHighlightsDeletionsSeen();
            if (!hasUnsent && !hasOldDeletions && !(takesOver && hasNews)) {
                return true;
            }
            if (file == null) {
                direction = MoonSyncDirection.TO_MOON;
                if (isWanted && !isHeldBack) {
                    return send(store, null, MoonAnnotationFile.of(newHeader(Optional.empty()), List.of()), new Settled(here, planWithoutMoon(here)));
                }
                waitForMoon(null, here);
                return true;
            }
            boolean wasUnread = madeFiles.isUnread(link.userId(), link.moonFileName());
            if (madeFiles.forgetIfMoonWrote(link, file) && wasUnread) {
                // As when it writes the position: it can have opened the book before Grimmory's place was there.
                matchRepository.setPlaceUnknown(link.matchId(), link.moonFileName(), true);
            }
            MoonAnnotationFile notes = store.read(file.name()).map(MoonAnnotationFile::parse).orElse(null);
            if (notes == null) {
                return true;
            }
            // An older version of Grimmory wrote to Moon+'s file without writing the size down.
            boolean isSizeUnread = sizeOnPhone.isEmpty() && !hasOnlyOurNotes;
            if (!isLastWrittenHere || isSizeUnread) {
                notes.header().ifPresent(header -> takeSize(header, file.modifiedAt()));
            }
            Settled settled = settle(file, notes.records(), new MoonHighlightPlan.Source(takesOver, deletesHere, hasNews, writer, file.modifiedAt(),
                    MoonNotePlace.parse(match.getHighlightsPlaces()))).orElse(null);
            return settled == null || !sends || send(store, file, notes, settled);
        }

        /** What isn't here of Grimmory's own file was deleted here, but not when the book file came to another book since: that never had it. */
        private boolean hasNews(MoonFile file, MoonBookMatchEntity match) {
            Long lastBook = match.getHighlightsBookId();
            boolean isSameBook = Long.valueOf(link.bookId()).equals(lastBook);
            return hasOnlyOurNotes ? lastBook != null && !isSameBook : !isSameBook || !file.md5().equals(match.getHighlightsMd5());
        }

        /** Moon+ gives the size of its own copy. A file with only deleted notes has none. */
        private void takeSize(MoonAnnotationHeader header, Instant writtenAt) {
            if (header.size().isEmpty()) {
                return;
            }
            SizeOnPhone said = new SizeOnPhone(header.size().getAsInt(), writtenAt);
            if (!dryRun) {
                matchRepository.setPhoneSize(link.matchId(), link.moonFileName(), said.bytes(), said.at());
            }
            sizeOnPhone = SizeOnPhone.latest(sizeOnPhone, Optional.of(said));
        }

        private Here readHere() {
            return transactionTemplate.execute(_ -> {
                List<Annotation> annotations = annotationService.getAnnotationsForBook(link.userId(), link.bookId());
                Set<Long> inBook = annotations.stream().map(Annotation::getId).collect(Collectors.toSet());
                Map<Boolean, List<MoonHighlightEntity>> known = highlightRepository.findByMatchId(link.matchId()).stream()
                        .collect(Collectors.partitioningBy(one -> inBook.contains(one.getAnnotationId())));
                return new Here(annotations, known.get(true), deletedHighlights.awaitingPhone(link), known.get(false));
            });
        }

        /** Without what was deleted here since the plan was made, which it says nothing about: that is news for the next sync. */
        private Here readAfter(Here planned) {
            Here now = readHere();
            return new Here(now.annotations(), now.known(), now.deleted().stream().filter(planned.deleted()::contains).toList(), now.elsewhere());
        }

        private MoonCfiConverter book(List<MoonAnnotationRecord> records) {
            if (book == null) {
                book = link.readBook(phoneHighlights.among(records, notesMd5, link));
            }
            return book;
        }

        private boolean isStillLinked() {
            return matchRepository.findById(link.matchId()).filter(match -> match.getMoonFileName().equals(link.moonFileName())).isPresent();
        }

        // ---- From Moon+ ----

        /**
         * Works it out outside a transaction, as that reads the book, and again if someone changed a highlight in Grimmory in the meantime.
         *
         * @return empty when there is nothing more to do now
         */
        private Optional<Settled> settle(MoonFile file, List<MoonAnnotationRecord> records, MoonHighlightPlan.Source source) {
            for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                Here read = readHere();
                Planned planned = plan(records, read, source);
                Here here = planned.here();
                MoonHighlightPlan plan = planned.plan();
                try {
                    Commit commit = transactionTemplate.execute(_ -> commit(file, records, planned, read));
                    switch (commit.end()) {
                        case DONE -> {
                            commit.entry().ifPresent(entries::add);
                            return Optional.of(new Settled(dryRun ? asPlanned(here, plan) : readAfter(here), plan));
                        }
                        case UNLINKED -> {
                            return Optional.empty();
                        }
                        case OUTDATED -> log.debug("Moon+ sync: Grimmory's highlights changed while those of '{}' were looked at", link.moonFileName());
                    }
                } catch (ConcurrencyFailureException | DataIntegrityViolationException e) {
                    if (attempt == ATTEMPTS) {
                        throw e;
                    }
                    log.debug("Moon+ sync: Grimmory's highlights changed while those of '{}' were brought over", link.moonFileName(), e);
                }
            }
            log.debug("Moon+ sync: left the highlights of '{}' to the next sync, as Grimmory's keep changing", link.moonFileName());
            return Optional.empty();
        }

        /** What was deleted here without anyone noting it counts as any other that was. */
        private Planned plan(List<MoonAnnotationRecord> records, Here read, MoonHighlightPlan.Source source) {
            MoonHighlightPlan plan = planOf(records, read, source);
            if (plan.deletedUnnoted().isEmpty()) {
                return new Planned(read, List.of(), plan);
            }
            List<MoonDeletedHighlightEntity> unnoted = plan.deletedUnnoted().stream().map(this::asDeleted).toList();
            Here here = new Here(read.annotations(), read.known(), Stream.concat(read.deleted().stream(), unnoted.stream()).toList(), read.elsewhere());
            return new Planned(here, unnoted, planOf(records, here, source));
        }

        private MoonHighlightPlan planOf(List<MoonAnnotationRecord> records, Here here, MoonHighlightPlan.Source source) {
            return MoonHighlightPlan.of(link.bookId(), records, here.known(), here.deleted(), here.annotations(), () -> book(records), source);
        }

        private MoonDeletedHighlightEntity asDeleted(MoonHighlightPlan.Unnoted deleted) {
            CreateAnnotationRequest was = deleted.highlight();
            return DeletedHighlights.deletedHere(link.matchId(), deleted.key(), true, Annotation.builder().userId(link.userId()).bookId(was.getBookId()).cfi(was.getCfi())
                    .text(was.getText()).color(was.getColor()).style(was.getStyle()).note(was.getNote()).chapterTitle(was.getChapterTitle()).build());
        }

        /** @param before what the plan was made from */
        private Commit commit(MoonFile file, List<MoonAnnotationRecord> records, Planned planned, Here before) {
            MoonHighlightPlan plan = planned.plan();
            if (!isStillLinked()) {
                return Commit.UNLINKED;
            }
            if (!readHere().equals(before)) {
                return Commit.OUTDATED;
            }
            if (!dryRun) {
                planned.unnoted().forEach(deletedHighlights::add);
                highlightRepository.deleteAllInBatch(before.elsewhere());
                plan.steps().forEach(step -> take(step, plan.atRiskTime(step.key())));
                plan.confirmed().forEach(known -> confirm(known, plan.atRiskTime(MoonHighlightKey.of(known))));
                plan.lostThere().forEach(this::sendAgain);
                Map<Long, Annotation> annotations = byId(before);
                plan.deletedThere().forEach(known -> deletedHighlights.deleteHere(known, annotations.get(known.getAnnotationId())));
                plan.goneThere().forEach(deletedHighlights::setGoneFromPhone);
                plan.sentAsDeleted().forEach(deletedHighlights::setSent);
                rememberSeen(file, records);
            }
            MoonHighlightChanges changes = plan.changes();
            return new Commit(Commit.End.DONE, resultHere(changes).filter(_ -> takesOver)
                    .flatMap(result -> addToHistory(entry(result).highlights(changes).note(plan.isExact() ? null : MoonSyncNote.INEXACT))));
        }

        private static Map<Long, Annotation> byId(Here here) {
            return here.annotations().stream().collect(Collectors.toMap(Annotation::getId, Function.identity()));
        }

        /** Nothing in the file is news any more. What it had is needed for the next one, whichever way highlights are synced. */
        private void rememberSeen(MoonFile file, List<MoonAnnotationRecord> records) {
            matchRepository.setHighlightsPlaces(link.matchId(), link.moonFileName(), MoonNotePlace.format(MoonNotePlace.ofLive(records)));
            if (takesOver) {
                matchRepository.setHighlightsSeen(link.matchId(), link.moonFileName(), file.md5(), link.bookId(), deletesHere);
            }
        }

        /** @param atRiskTime {@link MoonHighlightPlan#atRiskTime} */
        private void take(MoonHighlightPlan.Step step, @Nullable Long atRiskTime) {
            Long annotationId = step.annotation();
            if (step.toMake() != null) {
                annotationId = annotationService.createAnnotation(link.userId(), step.toMake()).getId();
            }
            if (step.toChange() != null) {
                MoonHighlightContent content = step.toChange();
                annotationService.updateAnnotation(link.userId(), annotationId,
                        UpdateAnnotationRequest.builder().color(content.color()).style(content.style()).note(content.note()).build());
            }
            MoonHighlightEntity known = known(step, annotationId);
            boolean wasMadeHere = deletedHighlights.forget(link.matchId(), step.key());
            known.setMadeHere(known.isMadeHere() || wasMadeHere);
            if (atRiskTime != null) {
                known.setAtRiskTime(atRiskTime);
            }
            highlightRepository.save(known);
        }

        /**
         * What is known from now on. When Moon+'s own file has it, the phone has seen what was sent before, or has something newer. One that Grimmory wrote last
         * says nothing about that. One of Grimmory's that nothing is known of, or that had another place, can have been sent with it then, when Google's answer
         * was lost, and so was one that is only made here now, as the book file came to another book, if nothing in the file is of Moon+'s.
         */
        private MoonHighlightEntity known(MoonHighlightPlan.Step step, long annotationId) {
            boolean staysUnseen = isLastWrittenHere && step.known() != null && step.key().equals(MoonHighlightKey.of(step.known()));
            boolean canBeSent = isLastWrittenHere && !staysUnseen && (step.toMake() == null || hasOnlyOurNotes);
            MoonHighlightEntity known = known(step.known(), step.key(), annotationId);
            known.setLookHash(step.lookHash());
            known.setNoteHash(step.noteHash());
            if (canBeSent) {
                known.setSent(MoonSentHighlight.NEW);
            }
            return staysUnseen || canBeSent ? known : seen(known);
        }

        private MoonHighlightEntity known(@Nullable MoonHighlightEntity before, MoonHighlightKey key, long annotationId) {
            MoonHighlightEntity known = before == null ? new MoonHighlightEntity() : before;
            known.setMadeHere(hasOnlyOurNotes || before != null && before.isMadeHere() && key.equals(MoonHighlightKey.of(before)));
            known.setMatchId(link.matchId());
            known.setAnnotationId(annotationId);
            key.putInto(known);
            return known;
        }

        private static MoonHighlightEntity seen(MoonHighlightEntity known) {
            known.setSent(null);
            known.setLookSentTime(null);
            known.setNoteSentTime(null);
            known.setReplacedLooks(null);
            known.setReplacedNotes(null);
            known.setAtRiskTime(null);
            return known;
        }

        /**
         * Nothing that was sent about it is still on its way.
         *
         * @param atRiskTime {@link MoonHighlightPlan#atRiskTime}
         */
        private void confirm(MoonHighlightEntity known, @Nullable Long atRiskTime) {
            seen(known).setAtRiskTime(atRiskTime);
            highlightRepository.save(known);
        }

        /** It is gone from the phone without having been deleted there, or was changed here since. */
        private void sendAgain(MoonHighlightEntity known) {
            Long atRiskTime = known.getAtRiskTime();
            seen(known).setSent(MoonSentHighlight.NEW);
            known.setAtRiskTime(atRiskTime);
            highlightRepository.save(known);
        }

        /** Grimmory's side as it would be after the plan, to say in a dry run what would be sent. */
        private Here asPlanned(Here here, MoonHighlightPlan plan) {
            Map<Long, Annotation> annotations = byId(here);
            Map<Long, MoonHighlightEntity> known = here.known().stream().collect(Collectors.toMap(MoonHighlightEntity::getAnnotationId, Function.identity()));
            plan.steps().stream().filter(step -> step.annotation() != null).forEach(step -> {
                known.put(step.annotation(), known(step, step.annotation()));
                if (step.toChange() != null) {
                    Annotation changed = annotations.get(step.annotation());
                    changed.setColor(step.toChange().color());
                    changed.setStyle(step.toChange().style());
                    changed.setNote(step.toChange().note());
                }
            });
            plan.confirmed().forEach(Sync::seen);
            plan.lostThere().forEach(one -> one.setSent(MoonSentHighlight.NEW));
            plan.deletedThere().stream().map(MoonHighlightEntity::getAnnotationId).forEach(id -> {
                known.remove(id);
                annotations.remove(id);
            });
            return new Here(List.copyOf(annotations.values()), List.copyOf(known.values()), plan.stillThere(), List.of());
        }

        /** Empty for nothing to say, as when Moon+ only has another bookmark. */
        private static Optional<MoonSyncResult> resultHere(MoonHighlightChanges changes) {
            if (changes.added() + changes.changed() + changes.replaced() + changes.deleted() > 0) {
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

        // ---- To Moon+ ----

        /**
         * Of both sides, to tell whether anything changed since Grimmory's highlights were last sent. Being allowed to make files counts as that, as what
         * waited for one can go then, and so do another size of the book on the phone, which the file has to say, and that nothing holds the file back any more.
         *
         * @param file null when Moon+ has none
         */
        private String sentHash(@Nullable MoonFile file, Here here) {
            StringBuilder state = new StringBuilder().append(link.bookId()).append('\n').append(file == null ? NO_FILE : file.md5());
            here.annotations().stream().sorted(Comparator.comparing(Annotation::getId)).forEach(annotation -> {
                MoonHighlightContent content = MoonHighlightContent.inGrimmory(annotation);
                state.append('\n').append(annotation.getId()).append(' ').append(content.lookHash()).append(' ').append(content.noteHash());
            });
            if (deletesInMoon) {
                here.deleted().stream().map(MoonDeletedHighlightEntity::getId).sorted().forEach(id -> state.append("\ndeleted ").append(id));
            }
            if (makesFile) {
                state.append("\nmakes files");
            }
            if (isHeldBack) {
                state.append("\nheld back");
            }
            sizeOnPhone.ifPresent(size -> state.append("\nfor ").append(size.bytes()));
            return MoonHighlightKey.hash(state.toString());
        }

        /**
         * Whether the book had a file in Moon+'s folder that is gone now, so that someone deleted it. As with a position, none is made again then. The phone can
         * have highlights that a new file wouldn't have, and that would count as deleted there.
         */
        private boolean wasFileDeleted(MoonStore store, MoonBookMatchEntity match, Here here) {
            boolean hadHighlights = match.hasHadHighlightFile() || !here.known().isEmpty() || !here.elsewhere().isEmpty();
            return hadHighlights || stateRepository.existsById(link.matchId()) && store.find(MoonFile.positionName(link.moonFileName())).isEmpty();
        }

        /**
         * Moon+ takes the file only if the size is that of its own copy of the book, give or take 100,000 bytes, and doesn't say so if it isn't. It doesn't
         * read the other two ({@code BookDb.importNotesFromText}).
         *
         * @param before what the file has, if anything
         */
        private MoonAnnotationHeader newHeader(Optional<MoonAnnotationHeader> before) {
            String size = String.valueOf(sizeOnPhone.map(SizeOnPhone::bytes).orElseGet(link::size));
            return before.map(header -> new MoonAnnotationHeader(size, header.indent(), header.trim())).orElseGet(() -> new MoonAnnotationHeader(size, true, true));
        }

        /** Nothing to bring here or to settle. */
        private MoonHighlightPlan planWithoutMoon(Here here) {
            return MoonHighlightPlan.of(link.bookId(), List.of(), List.of(), List.of(), here.annotations(), () -> book(List.of()), MoonHighlightPlan.Source.ofNoFile());
        }

        /**
         * Grimmory may not make Moon+'s file. What waits for it is sent by itself once it is there, as both sides are looked at again then.
         *
         * @param file one that Moon+ can't import, as it only has deleted notes; null for none
         */
        private void waitForMoon(@Nullable MoonFile file, Here here) {
            direction = MoonSyncDirection.TO_MOON;
            int waiting = (int) MoonHighlightSending.countWaiting(here.known(), here.annotations());
            found.put(MoonWarningKind.HIGHLIGHTS_WAITING, waiting > 0 ? Optional.of(new Cause(MoonSyncResult.NO_MOON_FILE, null)) : Optional.empty());
            found.put(MoonWarningKind.HIGHLIGHT_BLOCKED, Optional.empty());
            transactionTemplate.execute(_ -> {
                if (!isStillLinked()) {
                    return NO_ENTRY;
                }
                if (!dryRun) {
                    rememberSent(sentHash(file, here), null);
                }
                return waiting > 0 ? addToHistory(entry(MoonSyncResult.NO_MOON_FILE).highlights(MoonHighlightChanges.waiting(waiting))) : NO_ENTRY;
            }).ifPresent(entries::add);
        }

        /**
         * @param file  null when Moon+ has none
         * @param there what is in it
         * @return false when Moon+ has changed its file meanwhile, or made it, and nothing was written
         */
        private boolean send(MoonStore store, @Nullable MoonFile file, MoonAnnotationFile there, Settled settled) {
            direction = MoonSyncDirection.TO_MOON;
            Here here = settled.here();
            BookOnPhone bookOnPhone = MoonHighlightSending.bookIn(there).orElse(makesFile ? BookOnPhone.named(link.moonFileName()) : null);
            if (bookOnPhone == null) {
                waitForMoon(file, here);
                return true;
            }
            MoonAnnotationFile notes = there.header().isEmpty() ? MoonHighlightSending.withFirstHeader(there, newHeader(Optional.empty()))
                    : sizeOnPhone.isPresent() ? there.withHeader(newHeader(there.header())) : there;
            // What is in Moon+'s own is on the phone already, whatever size it says.
            boolean hasOldSize = isLastWrittenHere && there.header().isPresent() && !notes.header().equals(there.header());
            MoonHighlightPlan plan = settled.plan();
            // With the other way on, the history has said already which changes in Moon+ stay, and which don't.
            MoonHighlightSending sending = MoonHighlightSending.of(notes, bookOnPhone, here.known(), deletesInMoon ? plan.stillThere() : List.of(), here.annotations(), plan.unclear(),
                    takesOver ? Set.of() : plan.kept(), () -> book(notes.records()));
            MoonHighlightChanges changes = sending.changes(takesOver ? 0 : plan.changes().replaced());
            found.put(MoonWarningKind.HIGHLIGHTS_WAITING, Optional.empty());
            found.put(MoonWarningKind.HIGHLIGHT_BLOCKED, sending.isBlocked() ? Optional.of(new Cause(MoonSyncResult.UNRESOLVABLE, null)) : Optional.empty());
            MoonFile written = null;
            if (!dryRun && (sending.isToBeWritten() || hasOldSize)) {
                if (!isStillLinked()) {
                    return true;
                }
                written = write(store, file, there.header().isPresent(), sending.toWrite().toBytes()).orElse(null);
                if (written == null) {
                    return false;
                }
            }
            MoonFile now = written;
            transactionTemplate.execute(_ -> commitSent(sending, changes, here, file, now)).ifPresent(entries::add);
            return true;
        }

        /**
         * @param file      as it is; null when there is none
         * @param hasHeader whether that has one, without which Moon+ imports nothing: it only has deleted notes then
         * @return empty when Moon+ was faster
         */
        private Optional<MoonFile> write(MoonStore store, @Nullable MoonFile file, boolean hasHeader, byte[] content) {
            // For any file, but only as long as the link. That a file is Grimmory's own outlasts it.
            matchRepository.setHighlightsWrittenFrom(link.matchId(), link.moonFileName(), link.bookId());
            matchRepository.setHighlightsWriting(link.matchId(), link.moonFileName(), notesMd5, DigestUtils.md5DigestAsHex(content));
            if (file != null) {
                return hasHeader ? madeFiles.replace(link, store, file, content) : madeFiles.takeOver(link, store, file, content);
            }
            return madeFiles.make(link, store, MoonFile.notesName(link.moonFileName()), content);
        }

        /**
         * @param file    as it was; null when there was none
         * @param written as it is now; null when nothing was written
         */
        private Optional<MoonSyncHistoryEntry> commitSent(MoonHighlightSending sending, MoonHighlightChanges changes, Here here, @Nullable MoonFile file,
                                                          @Nullable MoonFile written) {
            if (!isStillLinked()) {
                return NO_ENTRY;
            }
            if (!dryRun) {
                // Someone can have deleted one meanwhile.
                Set<Long> stillHere = readHere().annotations().stream().map(Annotation::getId).collect(Collectors.toSet());
                sending.sent().stream().filter(one -> stillHere.contains(one.annotationId())).forEach(this::remember);
                Map<Long, Annotation> annotations = byId(here);
                sending.sent().stream().filter(one -> one.known() == null && !stillHere.contains(one.annotationId()))
                        .forEach(one -> deletedHighlights.addDeletedOnTheWay(link.matchId(), one.key(), annotations.get(one.annotationId())));
                sending.deleted().forEach(deletedHighlights::setSent);
                rememberSent(sentHash(written == null ? file : written, here), written);
                if (written != null) {
                    rememberSeen(written, sending.toWrite().records());
                }
            }
            if (sending.hasNews()) {
                return addToHistory(entry(MoonSyncResult.APPLIED).highlights(changes).note(sending.isExact() ? null : MoonSyncNote.INEXACT));
            }
            if (changes.kept() > 0) {
                return addToHistory(entry(MoonSyncResult.MOON_NEWER).highlights(changes));
            }
            return changes.leftOut() > 0 ? addToHistory(entry(MoonSyncResult.UNRESOLVABLE).highlights(changes)) : NO_ENTRY;
        }

        private void remember(MoonHighlightSending.Sent sent) {
            MoonHighlightEntity known = known(sent.known(), sent.key(), sent.annotationId());
            sent.look().putIntoLookOf(known);
            sent.note().putIntoNoteOf(known);
            known.setMadeHere(known.isMadeHere() || sent.sent() == MoonSentHighlight.NEW);
            known.setSent(sent.sent());
            deletedHighlights.forget(link.matchId(), sent.key());
            highlightRepository.save(known);
        }

        /** @param written null when nothing was: the last one stays the last */
        private void rememberSent(String sentHash, @Nullable MoonFile written) {
            String writtenMd5 = written != null ? written.md5()
                    : matchRepository.findById(link.matchId()).map(MoonBookMatchEntity::getHighlightsWrittenMd5).orElse(null);
            matchRepository.setHighlightsSent(link.matchId(), link.moonFileName(), sentHash, writtenMd5);
        }

        // ---- What came of it ----

        /** In a transaction, it only counts once that is through: {@link #entries} gets it then. */
        private Optional<MoonSyncHistoryEntry> addToHistory(MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry) {
            return history.add(link.bookFileId(), entry.build());
        }

        private MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(MoonSyncResult result) {
            return MoonSyncHistoryEntity.builder().userId(link.userId()).direction(direction).kind(MoonSyncKind.HIGHLIGHTS)
                    .result(result).moonFileName(link.moonFileName()).dryRun(dryRun);
        }

        private Optional<Cause> failure(MoonSyncDirection of) {
            return entries.stream().filter(entry -> entry.direction() == of && entry.result().isFailure()).findFirst().map(Cause::of);
        }

        /** As with progress, a dry run only says that it fails: nothing it does settles a warning about sending. */
        private Map<MoonWarningKind, Optional<Cause>> whatIsWrong() {
            Map<MoonWarningKind, Optional<Cause>> wrong = new EnumMap<>(MoonWarningKind.class);
            Optional<Cause> notRead = failure(MoonSyncDirection.TO_GRIMMORY);
            wrong.put(MoonWarningKind.HIGHLIGHTS_FAILED, notRead);
            if (sends && !dryRun) {
                wrong.putAll(found);
                if (notRead.isEmpty()) {
                    wrong.put(MoonWarningKind.HIGHLIGHTS_NOT_SENT, failure(MoonSyncDirection.TO_MOON));
                }
            }
            wrong.putAll(MoonWarningService.aboutFolder(entries, sawFolder));
            return wrong;
        }
    }
}
