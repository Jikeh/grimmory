package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.repository.AnnotationRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.zip.DeflaterOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** Highlights on both sides, in one chapter: of Ulysses the XII that the phone's captures are from, unless a subclass has another book. */
abstract class HighlightSyncDatabaseTest extends MoonSyncDatabaseTest {

    static final String NOTES = "Ulysses.epub.an";
    static final int CHAPTER = 15;
    /** Moon+'s own, on the phone of the captures. */
    static final int BLUE = 1996532479;
    static final int RED = 0x77FF0000;
    static final String NAVY = "That\u2019s your glorious British navy";
    static final String CITIZEN = "says the citizen";

    @Autowired
    AnnotationRepository annotationRepository;
    @Autowired
    AnnotationService annotationService;
    @Autowired
    MoonHighlightRepository highlightRepository;
    @Autowired
    MoonSyncAll syncAll;

    MoonChapterText chapter;

    @BeforeEach
    void onlyHighlights() {
        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        EpubPackage inMoon = SyncedBooks.read(file).moonFiles();
        chapter = MoonChapterText.of(MoonChapterAssembly.of(inMoon).chapter(chapterNumber()).orElseThrow(), inMoon, MoonRenderMode.DEFAULT);
    }

    /** Of the chapter that the highlights are in. */
    int chapterNumber() {
        return CHAPTER;
    }

    // ---- In Moon+ ----

    void moonHas(Instant at, MoonAnnotationRecord... records) {
        moonHas(bookFileName(), at, records);
    }

    void moonHas(String moonFileName, Instant at, MoonAnnotationRecord... records) {
        drive.advance(Duration.between(drive.instant(), at));
        store.write(moonFileName + ".an", MoonAnnotationFile.of(new MoonAnnotationHeader("1438506", true, true), numbered(records)).toBytes());
    }

    /** As in every upload of Moon+'s. */
    private List<MoonAnnotationRecord> numbered(MoonAnnotationRecord... records) {
        long start = drive.instant().getEpochSecond() % 1000;
        List<MoonAnnotationRecord> numbered = new ArrayList<>();
        Arrays.stream(records).forEach(each -> numbered.add(new MoonAnnotationRecord(String.valueOf(start + numbered.size()), each.filename(), each.path(),
                each.lowerPath(), each.chapter(), each.split(), each.offset(), each.length(), each.color(), each.time(), each.bookmark(), each.note(), each.text(),
                each.underline(), each.strikethrough(), each.bak())));
        return numbered;
    }

    String shown() {
        return chapter.rendered(0).text();
    }

    /** On the first place in the chapter that has the text. */
    MoonAnnotationRecord highlight(String text) {
        int offset = shown().indexOf(text);
        assertThat(offset).as(text).isPositive();
        return new MoonAnnotationRecord("1", "Ulysses", "/sdcard/Books/" + bookFileName(), "/sdcard/books/" + bookFileName().toLowerCase(Locale.ROOT), chapterNumber(), 0, offset,
                text.length(), BLUE, NOW.toEpochMilli(), "", "", text, "0", "0", "0");
    }

    static MoonAnnotationRecord moved(MoonAnnotationRecord one, int chapter, int split, long offset) {
        return new MoonAnnotationRecord(one.id(), one.filename(), one.path(), one.lowerPath(), chapter, split, offset, one.highlightedText().length(), one.color(),
                one.time(), one.bookmark(), one.note(), one.text(), one.underline(), one.strikethrough(), one.bak());
    }

    static MoonAnnotationRecord at(Instant time, MoonAnnotationRecord one) {
        return one.withTime(time.toEpochMilli());
    }

    static MoonAnnotationRecord styled(MoonAnnotationRecord one, String underline, String strikethrough, String squiggly) {
        return one.withLook(one.color(), underline, strikethrough, squiggly);
    }

    MoonAnnotationRecord bookmark(String name) {
        return new MoonAnnotationRecord("2", "Ulysses.epub", "/a", "/a", chapterNumber(), 0, 0, 0, BLUE, NOW.toEpochMilli(), name, "", "", "0", "0", "0");
    }

    /** Moon+ has the book, but no highlight file of it. */
    void linkWithoutNotes() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
    }

    /** What Moon+ writes once a highlight or bookmark was deleted there. */
    static MoonAnnotationRecord deleted(MoonAnnotationRecord one) {
        return new MoonAnnotationRecord("0", "0", "0", "0", one.chapter(), one.split(), one.offset(), 0, 0, one.time(), one.bookmark(), one.note(), "0", "0", "0",
                MoonAnnotationRecord.DELETED_MARKER);
    }

    /** What Moon+ uploads once it has no live note of the book any more: no header, and only these. */
    void moonHasOnlyDeleted(Instant at, MoonAnnotationRecord... highlights) {
        moonHasOnlyDeleted(bookFileName(), at, highlights);
    }

    void moonHasOnlyDeleted(String moonFileName, Instant at, MoonAnnotationRecord... highlights) {
        drive.advance(Duration.between(drive.instant(), at));
        store.write(moonFileName + ".an", zipped(Arrays.stream(highlights).map(one -> "#\n" + lines(deleted(one))).collect(Collectors.joining())));
    }

    /** Of highlights sent to Moon+. */
    static MoonHighlightChanges sent(int added, int changed) {
        return new MoonHighlightChanges(added, changed, 0, 0, 0, 0, 0, List.of());
    }

    MoonAnnotationFile notes() {
        return MoonAnnotationFile.parse(store.read(MoonFile.notesName(bookFileName())).orElseThrow());
    }

    MoonFile notesFile() {
        return store.find(MoonFile.notesName(bookFileName())).orElseThrow();
    }

    /** Moon+'s only highlight of a text. */
    MoonAnnotationRecord in(String text) {
        List<MoonAnnotationRecord> there = notes().highlights().stream().filter(record -> record.text().equals(text)).toList();
        assertThat(there).as(text).hasSize(1);
        return there.getFirst();
    }

    /** As Moon+ writes them, also when that is more than one for a column. */
    static String lines(MoonAnnotationRecord one) {
        return String.join("\n", one.id(), one.filename(), one.path(), one.lowerPath(), "" + one.chapter(), "" + one.split(), "" + one.offset(), "" + one.length(),
                "" + one.color(), "" + one.time(), one.bookmark(), one.note(), one.text(), one.underline(), one.strikethrough(), one.bak()) + "\n";
    }

    static byte[] zipped(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out)) {
            deflater.write(text.getBytes(UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** @param times how often, before Grimmory writes to Moon+'s folder */
    void beforeWriting(int times, Runnable step) {
        AtomicInteger writes = new AtomicInteger();
        whenWriting((_, write) -> {
            if (writes.getAndIncrement() < times) {
                step.run();
            }
            return write.get();
        });
    }

    /** It does write the next version of a file, but says that it failed. */
    void loseTheAnswer(String name) {
        afterWriting(name, () -> {
            throw new MoonStoreException(Problem.UNREACHABLE, "The test asked for it");
        });
    }

    /** @param step once, after Grimmory wrote a file and before it hears of that */
    void afterWriting(String name, Runnable step) {
        AtomicBoolean isDone = new AtomicBoolean();
        whenWriting((written, write) -> {
            Optional<MoonFile> result = write.get();
            if (written.equals(name) && !isDone.getAndSet(true)) {
                step.run();
            }
            return result;
        });
    }

    /** @param how given the name of the file and what writes it */
    private void whenWriting(BiFunction<String, Supplier<Optional<MoonFile>>, Optional<MoonFile>> how) {
        MoonStore changing = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            Optional<MoonFile> lastSeen = call.getArgument(2);
            return how.apply(call.getArgument(0), () -> store.writeIfUnchanged(call.getArgument(0), call.getArgument(1), lastSeen));
        }).when(changing).writeIfUnchanged(any(), any(), any());
        factory().store = changing;
    }

    MoonSyncHistoryEntry syncOne() {
        List<MoonSyncHistoryEntry> entries = sync();
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    // ---- In Grimmory ----

    String cfiOf(String text) {
        return converter.toSelection(chapterNumber(), 0, shown().indexOf(text), text.length()).map(MoonCfiConverter.ReaderSelection::cfi).orElseThrow();
    }

    /** Made in Grimmory's reader. */
    long highlightHere(String cfi, String text, String color, String note, Instant at) {
        Annotation made = annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(bookId).cfi(cfi).text(text).color(color).note(note).build());
        updatedAt(made.getId(), at);
        return made.getId();
    }

    void changeHere(String note, Instant at) {
        changeHere(annotations().getFirst().getId(), UpdateAnnotationRequest.builder().note(note).build(), at);
    }

    void changeHere(long id, UpdateAnnotationRequest change, Instant at) {
        annotationService.updateAnnotation(userId, id, change);
        updatedAt(id, at);
    }

    void updatedAt(long id, Instant at) {
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE AnnotationEntity a SET a.updatedAt = :at WHERE a.id = :id")
                .setParameter("at", LocalDateTime.ofInstant(at, ZoneId.systemDefault())).setParameter("id", id).executeUpdate());
    }

    /** The linked user's, in the order they were made. */
    List<AnnotationEntity> annotations() {
        return annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(bookId, userId).stream()
                .sorted(Comparator.comparing(AnnotationEntity::getId)).toList();
    }

    AnnotationEntity only() {
        assertThat(annotations()).hasSize(1);
        return annotations().getFirst();
    }

    List<MoonHighlightEntity> known() {
        return highlightRepository.findAll();
    }

    /** About single books, for the linked user. */
    List<MoonSyncWarning> warnings() {
        return controller.getWarnings().books();
    }

    void syncAll() {
        signIn(userId, true);
        controller.syncAll();
        awaitSyncAll();
        signIn(userId, false);
    }

    void awaitSyncAll() {
        Instant until = Instant.now().plusSeconds(60);
        while (syncAll.last().running() && Instant.now().isBefore(until)) {
            Thread.onSpinWait();
        }
        assertThat(syncAll.last().running()).isFalse();
    }
}
