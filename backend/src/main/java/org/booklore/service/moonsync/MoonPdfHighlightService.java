package org.booklore.service.moonsync;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.request.PdfAnnotationChanges;
import org.booklore.model.dto.settings.MoonSyncSettings;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonPdfHighlightEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonPdfHighlightRepository;
import org.booklore.service.book.PdfAnnotationService;
import org.booklore.service.moonsync.MoonPdfHighlightPlan.Writer;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonPdfNote;
import org.booklore.service.moonsync.position.pdf.PdfBook;
import org.booklore.service.moonsync.position.pdf.PdfCopy;
import org.booklore.service.moonsync.position.pdf.PdfMarkup;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Highlights of PDFs. Those of Moon+ come to Grimmory as in other books. To Moon+ only new ones go: it ignores what is changed or deleted in its file, and shows what
 * is in the PDF on the phone. What the phone doesn't have that way comes with the next download of the PDF ({@link #countOutdatedOnPhone}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
class MoonPdfHighlightService {

    private static final int ATTEMPTS = 3;

    private final MoonStoreFactory storeFactory;
    private final MoonBookMatchRepository matchRepository;
    private final MoonPdfHighlightRepository highlightRepository;
    private final MoonMadeFiles madeFiles;
    private final MoonDownloads downloads;
    private final DeletedHighlights deletedHighlights;
    private final PdfAnnotationService annotationService;
    private final MoonSyncHistory history;
    private final MoonWarningService warnings;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    /** Called by {@link MoonHighlightService#sync}, which sees to it that only one runs at a time for a file. */
    List<MoonSyncHistoryEntry> sync(MoonLinkedFile link, MoonSyncSettings settings) {
        Sync sync = new Sync(link, settings);
        sync.run();
        warnings.settle(link, sync::whatIsWrong);
        return sync.entries;
    }

    /**
     * How many highlights the phone doesn't have as they are here, and won't get without downloading the PDF again. None while that wouldn't bring them, as in a dry run, or
     * while Grimmory doesn't know what was highlighted on the phone, which would be missing in the download.
     */
    long countOutdatedOnPhone(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!link.isPdf() || !link.holdsHighlights() || !settings.getHighlights().isToGrimmory() || settings.getRunning().isDryRun()) {
            return 0;
        }
        return annotationsOf(link).map(here -> MoonPdfHighlightPlan.countOutdatedOnPhone(knownOf(link), here, MoonHighlightService.isSent(link, settings))).orElse(0L);
    }

    private List<MoonPdfHighlightEntity> knownOf(MoonLinkedFile link) {
        return knownOf(link.matchId(), link.bookId());
    }

    private List<MoonPdfHighlightEntity> knownOf(long matchId, long bookId) {
        return highlightRepository.findByMatchId(matchId).stream().filter(one -> one.getBookId() == bookId).toList();
    }

    // ---- The PDF as the phone is to have it ----

    /**
     * A copy of the PDF with the highlights that the phone is to have, as they are here now. Moon+ draws what is in the PDF, so this also brings it what was changed here,
     * and without what was deleted.
     *
     * @return empty when the PDF in the library will do, or there can't be a copy of it
     */
    Optional<PdfForPhone> copyForPhone(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!link.isPdf() || settings.getRunning().isDryRun() || !MoonHighlightService.isSynced(link, settings)) {
            return Optional.empty();
        }
        Path copy = null;
        try {
            List<PdfReaderHighlight> here = annotationsOf(link).orElse(List.of());
            Map<String, MoonPdfHighlightEntity> known = knownOf(link).stream().collect(Collectors.toMap(MoonPdfHighlightEntity::getAnnotationId, Function.identity()));
            boolean sends = MoonHighlightService.isSent(link, settings);
            List<PdfReaderHighlight> given = here.stream().filter(each -> MoonPdfHighlightPlan.isForPhone(known.get(each.id()), sends)).toList();
            if (given.isEmpty() && known.isEmpty()) {
                return Optional.empty();
            }
            copy = Files.createTempFile("moon-", ".pdf");
            PdfCopy.write(link.path(), copy, markups(link, given, known));
            return Optional.of(new PdfForPhone(copy, link.path().getFileName().toString(), () -> phoneHas(link, here, given)));
        } catch (IOException | RuntimeException e) {
            log.warn("Moon+ sync: '{}' is downloaded without its highlights, as they can't be written into it: {}", link.path().getFileName(), e.toString());
            delete(copy);
            return Optional.empty();
        }
    }

    private static List<PdfMarkup> markups(MoonLinkedFile link, List<PdfReaderHighlight> given, Map<String, MoonPdfHighlightEntity> known) {
        try (PdfBook book = PdfBook.open(link.path())) {
            return given.stream().map(each -> {
                MoonPdfHighlightEntity before = known.get(each.id());
                boolean isStillToCome = before == null || !before.isInMoonsFile() || before.isUnconfirmed();
                return each.markup(isStillToCome ? nameInMoon(each, book) : each.id());
            }).toList();
        }
    }

    /** What Moon+ calls a highlight that it draws: when its file brings that one later, it is there already ({@code PDFReader.pdfHasAnnotFromPDFNote}). */
    private static String nameInMoon(PdfReaderHighlight highlight, PdfBook book) {
        return book.page(highlight.page()).flatMap(page -> page.passage(highlight.boxes()).map(page.text()::text))
                .map(text -> String.valueOf(text.hashCode())).orElse(highlight.id());
    }

    private static void delete(@Nullable Path copy) {
        try {
            if (copy != null) {
                Files.deleteIfExists(copy);
            }
        } catch (IOException e) {
            log.warn("Moon+ sync: can't delete {}: {}", copy, e.toString());
        }
    }

    /** Whatever goes wrong here, the phone has its PDF. */
    private void phoneHas(MoonLinkedFile file, List<PdfReaderHighlight> here, List<PdfReaderHighlight> given) {
        try {
            // It can have been linked since.
            Optional<MoonBookMatchEntity> match = transactionTemplate.execute(_ -> matchRepository.findByUserIdAndBookFileId(file.userId(), file.bookFileId()));
            if (match.isEmpty()) {
                downloads.rememberPdfHighlights(file.userId(), file.bookFileId(), given.stream().map(MoonPdfHighlightService::toLine).collect(Collectors.joining("\n")));
                return;
            }
            downloads.rememberPdfHighlights(file.userId(), file.bookFileId(), null);
            long matchId = match.get().getId();
            transactionTemplate.executeWithoutResult(_ -> {
                Map<String, MoonPdfHighlightEntity> known = new HashMap<>();
                knownOf(matchId, file.bookId()).forEach(one -> known.put(one.getAnnotationId(), one));
                for (PdfReaderHighlight each : given) {
                    MoonPdfHighlightEntity row = known.computeIfAbsent(each.id(), id -> onlyInPdf(matchId, file.bookId(), id, each.page(), each.content().lookHash(), each.content().noteHash()));
                    row.setOnPhone(each.content().lookHash(), each.content().noteHash());
                    row.setMoonTime(row.getMoonTime() == null ? 0 : row.getMoonTime());
                }
                Set<String> ids = here.stream().map(PdfReaderHighlight::id).collect(Collectors.toSet());
                known.values().stream().filter(one -> !ids.contains(one.getAnnotationId())).forEach(one -> one.setPhoneGone(true));
                highlightRepository.saveAllAndFlush(known.values());
                // The next sync is to look again what still waits to be sent.
                matchRepository.setHighlightsSent(matchId, match.get().getMoonFileName(), null, match.get().getHighlightsWrittenMd5());
            });
        } catch (RuntimeException e) {
            log.warn("Moon+ sync: can't remember which highlights of '{}' the phone has: {}", file.moonFileName(), e.toString());
        }
    }

    private static MoonPdfHighlightEntity onlyInPdf(long matchId, long bookId, String annotationId, int page, String look, String note) {
        MoonPdfHighlightEntity row = MoonPdfHighlightEntity.notInMoonsFile(matchId, bookId, annotationId, page, MoonHighlightKey.hash(annotationId), look, note);
        row.setMoonTime(0L);
        return row;
    }

    private static String toLine(PdfReaderHighlight highlight) {
        return String.join("\t", highlight.id(), String.valueOf(highlight.page()), highlight.content().lookHash(), highlight.content().noteHash());
    }

    /** What was in the PDF when Moon+ downloaded it, before the book was linked. */
    private void rememberDownload(MoonLinkedFile link) {
        downloads.takePdfHighlights(link).ifPresent(lines -> transactionTemplate.executeWithoutResult(_ -> {
            Set<String> known = highlightRepository.findByMatchId(link.matchId()).stream().map(MoonPdfHighlightEntity::getAnnotationId).collect(Collectors.toSet());
            highlightRepository.saveAllAndFlush(lines.lines().map(line -> line.split("\t")).filter(line -> !known.contains(line[0]))
                    .map(line -> onlyInPdf(link.matchId(), link.bookId(), line[0], Integer.parseInt(line[1]), line[2], line[3])).toList());
        }));
    }

    private Optional<List<PdfReaderHighlight>> annotationsOf(MoonLinkedFile link) {
        return annotationService.annotationsOf(link.userId(), link.bookId()).map(items -> items.stream().map(PdfReaderHighlight::of).flatMap(Optional::stream).toList());
    }

    /** One sync of the highlights of one PDF. */
    private final class Sync {

        private final MoonLinkedFile link;
        private final boolean dryRun;
        private final boolean takesOver;
        private final boolean deletesHere;
        private final boolean sends;
        private final MoonSyncSettings settings;
        private final List<MoonSyncHistoryEntry> entries = new ArrayList<>();
        private final Map<MoonWarningKind, Optional<Cause>> found = new EnumMap<>(MoonWarningKind.class);
        private MoonSyncDirection direction;
        private boolean sawFolder;

        Sync(MoonLinkedFile link, MoonSyncSettings settings) {
            this.link = link;
            this.settings = settings;
            this.dryRun = settings.getRunning().isDryRun();
            this.takesOver = settings.getHighlights().isToGrimmory();
            this.deletesHere = MoonHighlightService.deletesHere(settings);
            this.sends = MoonHighlightService.isSent(link, settings);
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
                addToHistory(entry(MoonSyncResult.FAILED).problem(e.getProblem()));
            } catch (MoonFormatException e) {
                log.warn("Moon+ sync: the highlight file of '{}' can't be understood: {}", link.moonFileName(), e.getMessage());
                addToHistory(entry(MoonSyncResult.UNREADABLE));
            } catch (RuntimeException e) {
                log.error("Moon+ sync: syncing the highlights of '{}' {} failed", link.moonFileName(), direction, e);
                addToHistory(entry(MoonSyncResult.FAILED));
            }
        }

        /** @return false when Moon+ has changed its file before Grimmory could write to it */
        private boolean syncOnce() {
            MoonStore store = storeFactory.open(MoonBookLinkService.connection(settings.getConnection()));
            MoonFile file = store.find(MoonFile.notesName(link.moonFileName())).orElse(null);
            sawFolder = true;
            MoonBookMatchEntity match = matchRepository.findById(link.matchId()).filter(each -> each.getMoonFileName().equals(link.moonFileName())).orElse(null);
            List<PdfReaderHighlight> here = annotationsOf(link).orElse(null);
            if (match == null) {
                return true;
            }
            if (here == null) {
                return file == null || !takesOver || leaveOutAll(store, file);
            }
            if (!dryRun) {
                rememberDownload(link);
            }
            boolean hasNews = file != null && !(file.md5().equals(match.getHighlightsMd5()) && Long.valueOf(link.bookId()).equals(match.getHighlightsBookId()));
            boolean hasUnsent = sends && !stateOf(file, here).equals(match.getHighlightsSentHash());
            // What was deleted in Moon+ before that was synced.
            boolean hasOldDeletions = file != null && deletesHere && !match.isHighlightsDeletionsSeen();
            if (!hasUnsent && !hasOldDeletions && !(takesOver && hasNews)) {
                return true;
            }
            if (file == null) {
                waitForMoon(here);
                return true;
            }
            MoonPdfAnnotationFile notes = read(store, file).orElse(null);
            if (notes == null) {
                return false;
            }
            try (PdfBook book = PdfBook.open(link.path())) {
                if (takeOver(file, writerOf(file, match), notes, book)) {
                    return !sends || send(store, file, notes, book);
                }
                return true;
            }
        }

        private Optional<MoonPdfAnnotationFile> read(MoonStore store, MoonFile file) {
            return store.read(file.name()).filter(file::has).map(MoonAnnotationFile::unpack).map(MoonPdfAnnotationFile::parseText);
        }

        /** While Grimmory's are in the format of its former reader: that stores them anew once someone changes one. The history says so. */
        private boolean leaveOutAll(MoonStore store, MoonFile file) {
            MoonPdfAnnotationFile notes = read(store, file).orElse(null);
            if (notes == null) {
                return false;
            }
            LeftOutHighlights leftOut = new LeftOutHighlights();
            notes.notes().stream().filter(MoonPdfNote::isHighlight).forEach(note -> leftOut.add(note.text().strip(), MoonHighlightProblem.OLD_FORMAT));
            if (leftOut.count() > 0) {
                addToHistory(entry(MoonSyncResult.UNRESOLVABLE).highlights(new MoonHighlightChanges(0, 0, 0, 0, 0, 0, leftOut.count(), leftOut.examples())));
            }
            return true;
        }

        private Writer writerOf(MoonFile file, MoonBookMatchEntity match) {
            if (!match.isHighlightsWrittenAs(file.md5())) {
                return Writer.MOON;
            }
            // It was only renamed, or written while nothing came here.
            return takesOver && match.getHighlightsMd5() == null ? Writer.GRIMMORY_UNREAD : Writer.GRIMMORY;
        }

        // ---- From Moon+ ----

        /** @return false when the file is linked to another one of Moon+'s by now, or someone is changing the same highlights here */
        private boolean takeOver(MoonFile file, Writer writer, MoonPdfAnnotationFile notes, PdfBook book) {
            List<PdfReaderHighlight> here = annotationsOf(link).orElse(List.of());
            MoonPdfHighlightPlan plan = MoonPdfHighlightPlan.of(notes, highlightRepository.findByMatchId(link.matchId()), here, book::page,
                    new MoonPdfHighlightPlan.Source(takesOver, deletesHere, sends, link.matchId(), link.bookId(), book.pageCount(), downloadedAt(), writer), objectMapper);
            if (!isStillLinked()) {
                return false;
            }
            if (!dryRun) {
                if (plan.changesGrimmory() && !annotationService.changeIfAsSeen(link.userId(), link.bookId(), new PdfAnnotationChanges(plan.created(), plan.updated(), plan.deleted()),
                        here.stream().map(PdfReaderHighlight::item).toList())) {
                    return false;
                }
                Map<String, PdfReaderHighlight> before = here.stream().collect(Collectors.toMap(PdfReaderHighlight::id, Function.identity()));
                transactionTemplate.executeWithoutResult(_ -> {
                    plan.toSave().stream().filter(MoonPdfHighlightEntity::isInMoonsFile).forEach(deletedHighlights::forgetOfPdf);
                    plan.deletedThere().forEach(one -> deletedHighlights.addOfPdf(one, before.get(one.getAnnotationId()), link.userId()));
                    highlightRepository.deleteAllInBatch(plan.toForget());
                    highlightRepository.saveAllAndFlush(plan.toSave());
                    if (takesOver) {
                        matchRepository.setHighlightsSeen(link.matchId(), link.moonFileName(), file.md5(), link.bookId(), deletesHere);
                    }
                });
            }
            if (takesOver) {
                MoonHighlightChanges changes = plan.changes();
                MoonHighlightService.resultHere(changes).ifPresent(result -> addToHistory(entry(result).highlights(changes)));
            }
            return true;
        }

        private long downloadedAt() {
            return downloads.isLast(link.userId(), link.bookFileId(), link.moonFileName()) ? downloads.of(link.userId(), link.bookFileId()).map(last -> last.at().toEpochMilli()).orElse(0L) : 0;
        }

        // ---- To Moon+ ----

        /** Of both sides, to tell whether anything changed since Grimmory's highlights were last sent. */
        private String stateOf(@Nullable MoonFile file, List<PdfReaderHighlight> here) {
            StringBuilder state = new StringBuilder().append(link.bookId()).append('\n').append(file == null ? "" : file.md5());
            here.stream().sorted(Comparator.comparing(PdfReaderHighlight::id))
                    .forEach(each -> state.append('\n').append(each.id()).append(' ').append(each.content().lookHash()).append(' ').append(each.content().noteHash()));
            return MoonHighlightKey.hash(state.toString());
        }

        private void waitForMoon(List<PdfReaderHighlight> here) {
            direction = MoonSyncDirection.TO_MOON;
            Map<String, MoonPdfHighlightEntity> known = knownOf(link).stream().collect(Collectors.toMap(MoonPdfHighlightEntity::getAnnotationId, Function.identity()));
            // Those that came with the PDF don't wait for anything.
            long waiting = here.stream().filter(each -> !MoonPdfHighlightPlan.isOnPhone(known.get(each.id()), each)).count();
            found.put(MoonWarningKind.HIGHLIGHTS_WAITING, waiting == 0 ? Optional.empty() : Optional.of(new Cause(MoonSyncResult.NO_MOON_FILE, null)));
            if (!dryRun) {
                rememberSent(null, here, null);
            }
            if (waiting > 0) {
                addToHistory(entry(MoonSyncResult.NO_MOON_FILE).highlights(MoonHighlightChanges.waiting(Math.toIntExact(waiting))));
            }
        }

        private boolean send(MoonStore store, MoonFile file, MoonPdfAnnotationFile notes, PdfBook book) {
            direction = MoonSyncDirection.TO_MOON;
            List<PdfReaderHighlight> here = annotationsOf(link).orElse(List.of());
            found.put(MoonWarningKind.HIGHLIGHTS_WAITING, Optional.empty());
            if (notes.pages().isPresent() && notes.pages().getAsInt() != book.pageCount()) {
                // Another edition: the same page has another text there.
                if (!dryRun) {
                    rememberSent(file, here, null);
                }
                return true;
            }
            MoonPdfHighlightSending sending = MoonPdfHighlightSending.of(notes, highlightRepository.findByMatchId(link.matchId()), here, book::page, link.matchId(), link.bookId(),
                    Instant.now().toEpochMilli());
            MoonHighlightChanges changes = sending.changes();
            MoonFile written = null;
            if (!dryRun && !sending.notPutBack().isEmpty()) {
                transactionTemplate.executeWithoutResult(_ -> highlightRepository.saveAllAndFlush(sending.notPutBack()));
            }
            if (!dryRun && sending.isToBeWritten()) {
                byte[] content = notes.with(book.pageCount(), sending.notes()).toBytes();
                matchRepository.setHighlightsWriting(link.matchId(), link.moonFileName(), file.md5(), DigestUtils.md5DigestAsHex(content));
                written = madeFiles.replace(link, store, file, content).orElse(null);
                if (written == null) {
                    return false;
                }
            }
            if (!dryRun) {
                MoonFile now = written;
                transactionTemplate.executeWithoutResult(_ -> {
                    sending.sent().forEach(deletedHighlights::forgetOfPdf);
                    highlightRepository.saveAllAndFlush(sending.sent());
                    highlightRepository.saveAllAndFlush(sending.notSent());
                    highlightRepository.saveAllAndFlush(sending.putRight());
                    rememberSent(now == null ? file : now, here, now);
                });
            }
            if (changes.added() > 0) {
                addToHistory(entry(MoonSyncResult.APPLIED).highlights(changes));
            } else if (changes.leftOut() > 0) {
                addToHistory(entry(MoonSyncResult.UNRESOLVABLE).highlights(changes));
            }
            return true;
        }

        /** @param written null when nothing was */
        private void rememberSent(@Nullable MoonFile file, List<PdfReaderHighlight> here, @Nullable MoonFile written) {
            transactionTemplate.executeWithoutResult(_ -> {
                String writtenMd5 = written != null ? written.md5() : matchRepository.findById(link.matchId()).map(MoonBookMatchEntity::getHighlightsWrittenMd5).orElse(null);
                matchRepository.setHighlightsSent(link.matchId(), link.moonFileName(), stateOf(file, here), writtenMd5);
                if (written != null && takesOver) {
                    // Nothing in Grimmory's own file is news.
                    matchRepository.setHighlightsSeen(link.matchId(), link.moonFileName(), written.md5(), link.bookId(), deletesHere);
                }
            });
        }

        private boolean isStillLinked() {
            return matchRepository.findById(link.matchId()).filter(match -> match.getMoonFileName().equals(link.moonFileName())).isPresent();
        }

        // ---- What came of it ----

        private void addToHistory(MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry) {
            history.add(link.bookFileId(), entry.build()).ifPresent(entries::add);
        }

        private MoonSyncHistoryEntity.MoonSyncHistoryEntityBuilder entry(MoonSyncResult result) {
            return MoonSyncHistoryEntity.builder().userId(link.userId()).direction(direction).kind(MoonSyncKind.HIGHLIGHTS)
                    .result(result).moonFileName(link.moonFileName()).dryRun(dryRun);
        }

        private Optional<Cause> failure(MoonSyncDirection of) {
            return entries.stream().filter(entry -> entry.direction() == of && entry.result().isFailure()).findFirst().map(Cause::of);
        }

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
