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
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonPdfHighlightRepository;
import org.booklore.service.book.PdfAnnotationService;
import org.booklore.service.moonsync.MoonWarningService.Cause;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonFormatException;
import org.booklore.service.moonsync.position.format.MoonPdfAnnotationFile;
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

    /** How many highlights the phone doesn't have as they are here, and won't get without downloading the PDF again. */
    long countOutdatedOnPhone(MoonLinkedFile link, MoonSyncSettings settings) {
        if (!link.isPdf() || !MoonHighlightService.isSynced(link, settings)) {
            return 0;
        }
        return annotationsOf(link).map(here -> MoonPdfHighlightPlan.countOutdatedOnPhone(knownOf(link), here, MoonHighlightService.isSent(link, settings))).orElse(0L);
    }

    private List<MoonPdfHighlightEntity> knownOf(MoonLinkedFile link) {
        return highlightRepository.findByMatchId(link.matchId()).stream().filter(one -> one.getBookId() == link.bookId()).toList();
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
    private void phoneHas(MoonLinkedFile link, List<PdfReaderHighlight> here, List<PdfReaderHighlight> given) {
        try {
            transactionTemplate.executeWithoutResult(_ -> {
                if (!matchRepository.existsById(link.matchId())) {
                    return;
                }
                Map<String, MoonPdfHighlightEntity> known = new HashMap<>();
                knownOf(link).forEach(one -> known.put(one.getAnnotationId(), one));
                for (PdfReaderHighlight each : given) {
                    MoonPdfHighlightEntity row = known.get(each.id());
                    if (row == null) {
                        row = new MoonPdfHighlightEntity();
                        MoonPdfHighlightSending.remember(row, each, link.matchId(), link.bookId());
                        known.put(each.id(), row);
                    }
                    row.setOnPhone(each.content().lookHash(), each.content().noteHash());
                }
                Set<String> ids = here.stream().map(PdfReaderHighlight::id).collect(Collectors.toSet());
                known.values().stream().filter(one -> !ids.contains(one.getAnnotationId())).forEach(one -> one.setPhoneGone(true));
                highlightRepository.saveAllAndFlush(known.values());
            });
        } catch (RuntimeException e) {
            log.warn("Moon+ sync: can't remember which highlights of '{}' the phone has: {}", link.moonFileName(), e.toString());
        }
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
            if (match == null || here == null) {
                // Annotations in the format of the former reader: the reader stores them anew when it opens the book.
                return true;
            }
            boolean hasNews = file != null && !(file.md5().equals(match.getHighlightsMd5()) && Long.valueOf(link.bookId()).equals(match.getHighlightsBookId()));
            boolean hasUnsent = sends && !stateOf(file, here).equals(match.getHighlightsSentHash());
            if (!hasUnsent && !(takesOver && hasNews)) {
                return true;
            }
            if (file == null) {
                waitForMoon(here);
                return true;
            }
            MoonPdfAnnotationFile notes = store.read(file.name()).filter(file::has).map(MoonAnnotationFile::unpack).map(MoonPdfAnnotationFile::parseText).orElse(null);
            if (notes == null) {
                return false;
            }
            try (PdfBook book = PdfBook.open(link.path())) {
                if (takeOver(file, isMoons(file, match), notes, here, book)) {
                    return !sends || send(store, file, notes, book);
                }
                return true;
            }
        }

        /** Not when Grimmory wrote it, unless it was only renamed, with something in it that nobody has read yet. */
        private boolean isMoons(MoonFile file, MoonBookMatchEntity match) {
            return !match.isHighlightsWrittenAs(file.md5()) || takesOver && match.getHighlightsMd5() == null;
        }

        // ---- From Moon+ ----

        /** @return false when the file is linked to another one of Moon+'s by now */
        private boolean takeOver(MoonFile file, boolean isMoons, MoonPdfAnnotationFile notes, List<PdfReaderHighlight> here, PdfBook book) {
            MoonPdfHighlightPlan plan = MoonPdfHighlightPlan.of(notes, highlightRepository.findByMatchId(link.matchId()), here, book::page,
                    new MoonPdfHighlightPlan.Source(takesOver, deletesHere, link.matchId(), link.bookId(), book.pageCount(), isMoons), objectMapper);
            if (!isStillLinked()) {
                return false;
            }
            if (!dryRun) {
                if (plan.changesGrimmory()) {
                    annotationService.changeAnnotations(link.userId(), link.bookId(), new PdfAnnotationChanges(plan.created(), plan.updated(), plan.deleted()));
                }
                transactionTemplate.executeWithoutResult(_ -> {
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
            found.put(MoonWarningKind.HIGHLIGHTS_WAITING, here.isEmpty() ? Optional.empty() : Optional.of(new Cause(MoonSyncResult.NO_MOON_FILE, null)));
            if (!dryRun) {
                rememberSent(null, here, null);
            }
            if (!here.isEmpty()) {
                addToHistory(entry(MoonSyncResult.NO_MOON_FILE).highlights(MoonHighlightChanges.waiting(here.size())));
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
                    highlightRepository.saveAllAndFlush(sending.sent());
                    highlightRepository.saveAllAndFlush(sending.notSent());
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
