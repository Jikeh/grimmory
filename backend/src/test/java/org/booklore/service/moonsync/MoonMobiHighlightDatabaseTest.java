package org.booklore.service.moonsync;

import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.mobi.Mobi6Half;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Highlights of MOBI-family books, in both of their formats, at places that a phone gave ({@code moonsync/device/alice-azw.json}). That they
 * follow the rules for EPUBs all the way is in the scenarios.
 */
@DatabaseTest
@ParameterizedClass(name = "{0}")
@EnumSource(MoonMobiDatabaseTest.Format.class)
class MoonMobiHighlightDatabaseTest extends HighlightSyncDatabaseTest {

    private static final int ALICE_CHAPTER = 5;
    private static final String TIRED = "Alice was beginning to get very tired of sitting by her sister";
    private static final int TIRED_OFFSET = 24;
    private static final String REMARKABLE = "There was nothing so very remarkable in that, nor did";
    private static final int REMARKABLE_OFFSET = 616;
    private static final String YELLOW = "#FACC15";

    @Parameter
    private MoonMobiDatabaseTest.Format format;

    @Override
    String bookFileName() {
        return format == MoonMobiDatabaseTest.Format.AZW3 ? "Alice.azw" : "Alice.mobi";
    }

    @Override
    void restoreBook() throws IOException {
        if (format == MoonMobiDatabaseTest.Format.MOBI6) {
            Files.write(file, Mobi6Half.bytes());
            return;
        }
        copyBook("alice-azw.azw", bookFileName());
    }

    @Override
    int chapterNumber() {
        return ALICE_CHAPTER;
    }

    // ---- Both ways ----

    @Test
    void highlightsGoBothWaysWithTheirChanges() {
        settings.getHighlights().setToMoon(true);
        saveSettings();
        moonHas(NOW, highlight(TIRED).withNoteText("a note from the phone"));
        link();

        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));
        assertThat(in(TIRED).offset()).isEqualTo(TIRED_OFFSET);
        assertThat(only()).extracting(AnnotationEntity::getText, AnnotationEntity::getNote).containsExactly(TIRED, "a note from the phone");
        assertThat(Passages.of(file).covered(only().getCfi())).isEqualTo(TIRED);

        long second = highlightHere(cfiOf(REMARKABLE), REMARKABLE, YELLOW, "a note from Grimmory", SOON);
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(in(REMARKABLE)).extracting(MoonAnnotationRecord::chapter, MoonAnnotationRecord::split, MoonAnnotationRecord::offset, MoonAnnotationRecord::length, MoonAnnotationRecord::noteText)
                .containsExactly(ALICE_CHAPTER, 0, (long) REMARKABLE_OFFSET, REMARKABLE.length(), "a note from Grimmory");

        changeHere(second, UpdateAnnotationRequest.builder().note("another note").build(), LATER_ON);
        assertThat(syncOne().highlights()).isEqualTo(sent(0, 1));
        assertThat(in(REMARKABLE).noteText()).isEqualTo("another note");
        assertThat(sync()).isEmpty();
    }

    // ---- Which file ----

    @Test
    void thePrimaryFileBringsThemAlsoWhenThereIsAnEpub() throws IOException {
        prefer(format == MoonMobiDatabaseTest.Format.AZW3 ? BookFileType.AZW3 : BookFileType.MOBI);
        copyBook("ulysses.epub", "Ulysses.epub");
        long epub = addFile("Ulysses.epub", BookFileType.EPUB);
        moonHas(NOW, highlight(TIRED));
        moonIsAt("Ulysses.epub", PLACE, 33.8, NOW);
        link();

        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::bookFileId, MoonBookLink::synced).containsExactly(tuple(bookFileId, true), tuple(epub, false));
        pull();
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(TIRED);
    }

    @Test
    void anEpubBringsThemWhenThePrimaryFileIsAPdf() throws IOException {
        prefer(BookFileType.PDF);
        addAnotherFile(BookFileType.PDF);
        copyBook("ulysses.epub", "Ulysses.epub");
        long epub = addFile("Ulysses.epub", BookFileType.EPUB);
        moonHas(NOW, highlight(TIRED));
        moonIsAt("Ulysses.epub", PLACE, 33.8, NOW);
        link();

        assertThat(controller.getBookLinks(bookId)).filteredOn(MoonBookLink::synced).extracting(MoonBookLink::bookFileId).containsExactly(epub);
        assertThat(pull()).isEmpty();
    }

    @Test
    void withoutAnEpubItBringsThemWhenThePrimaryFileIsAPdf() {
        prefer(BookFileType.PDF);
        addAnotherFile(BookFileType.PDF);
        moonHas(NOW, highlight(TIRED));
        link();

        assertThat(pullOne().highlights().added()).isEqualTo(1);
    }

    // ---- Books without exact places ----

    /** As one that is protected, or a dictionary: that doesn't change, so it isn't tried again and again. */
    @Test
    void aBookThatCannotBeDecodedLeavesThemOutBothWays() throws IOException {
        settings.getHighlights().setToMoon(true);
        saveSettings();
        String cfi = cfiOf(REMARKABLE);
        moonHas(NOW, highlight(TIRED));
        byte[] before = moonsFile();
        link();
        Files.writeString(file, "not a book");
        highlightHere(cfi, REMARKABLE, YELLOW, null, NOW);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights).containsExactly(
                tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.UNRESOLVABLE, leftOut(TIRED)),
                tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE, leftOut(REMARKABLE)));

        assertThat(moonsFile()).isEqualTo(before);
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(REMARKABLE);
        assertThat(warnings()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    /** Nor does Moon+ get a file with nothing in it. */
    @Test
    void noFileIsMadeForABookThatCannotBeDecoded() throws IOException {
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        String cfi = cfiOf(REMARKABLE);
        linkWithoutNotes();
        Files.writeString(file, "not a book");
        highlightHere(cfi, REMARKABLE, YELLOW, null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.UNRESOLVABLE, leftOut(REMARKABLE));

        assertThat(store.find(bookFileName() + ".an")).isEmpty();
        assertThat(sync()).isEmpty();
    }

    /** It can be missing only just now. */
    @Test
    void aBookThatIsMissingIsTriedAgain() throws IOException {
        moonHas(NOW, highlight(TIRED));
        link();
        Files.delete(file);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.FAILED);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_FAILED);

        restoreBook();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(warnings()).isEmpty();
    }

    // ---- Steps ----

    private void prefer(BookFileType type) {
        transactionTemplate.executeWithoutResult(_ -> em.find(LibraryEntity.class, libraryId).setFormatPriority(List.of(type)));
    }

    private void copyBook(String resource, String name) throws IOException {
        try (InputStream book = getClass().getResourceAsStream("/moonsync/books/" + resource)) {
            Files.write(directory.resolve(name), book.readAllBytes());
        }
    }

    private byte[] moonsFile() {
        return store.read(bookFileName() + ".an").orElseThrow();
    }

    private static MoonHighlightChanges leftOut(String text) {
        return new MoonHighlightChanges(0, 0, 0, 0, 0, 0, 1, List.of(new LeftOut(text, MoonHighlightProblem.NO_PLACE)));
    }
}
