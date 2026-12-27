package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.position.epub.HighlightText;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Someone highlights in Moon+, and finds the highlights in Grimmory: on the same passage, which is looked up without the code that
 * brought them there ({@link Passages}).
 *
 * <p>As in {@link MoonScenariosDatabaseTest}, the phone, Moon+'s folder and the time are the subclass's, and a step only relies on what
 * a phone can do. What a scenario adds in Moon+, it takes away again.
 */
abstract class MoonHighlightScenariosDatabaseTest extends MoonSyncDatabaseTest {

    static final String BOOKMARK = "A bookmark of the tests";

    @Autowired
    AnnotationService annotationService;

    MoonReader phone;
    MoonStore folder;
    MoonBook onPhone;
    Passages passages;
    private final List<MoonPassage> highlighted = new ArrayList<>();
    private boolean bookmarked;

    abstract Path book();

    abstract MoonStore folder() throws IOException;

    abstract MoonReader phone();

    /** Whatever happens from here on is later than what happened before, for both sides. */
    abstract void timePasses();

    /** Two passages that can be highlighted on {@link #page}. */
    abstract MoonPassage first();

    abstract MoonPassage second();

    abstract MoonPage page();

    @Override
    String bookFileName() {
        return book().getFileName().toString();
    }

    @Override
    void restoreBook() throws IOException {
        Files.copy(book(), file);
    }

    @BeforeEach
    @Override
    void setUp() throws IOException {
        super.setUp();
        folder = folder();
        factory().store = folder;
        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        passages = Passages.of(book());
        onPhone = RealPhone.onPhone(bookFileName());
        phone = phone();
    }

    /** Also after a scenario that failed, or the next one would find its highlights. */
    @AfterEach
    void tidyUpOnThePhone() {
        if (highlighted.isEmpty() && !bookmarked) {
            return;
        }
        phone.forceStop();
        openThere();
        highlighted.forEach(passage -> phone.deleteHighlight(passage, DeleteWay.TRASH_BIN));
        if (bookmarked) {
            phone.deleteListed(BOOKMARK);
        }
        phone.close();
    }

    // ---- Scenarios ----

    @Test
    void aHighlightWithANoteAppearsAndItsChangesFollow() {
        onPhone(() -> highlight(first(), "a note from the phone"));
        link();
        assertThat(pullChanges().added()).isPositive();
        Annotation made = highlightOn(first());
        assertThat(made.getNote()).isEqualTo("a note from the phone");
        assertThat(made.getStyle()).isEqualTo("highlight");

        onPhone(() -> phone.editNote(first(), "another note"));
        assertThat(pullChanges()).isEqualTo(changed(1));
        Annotation edited = highlightOn(first());
        assertThat(edited.getId()).isEqualTo(made.getId());
        assertThat(edited.getNote()).isEqualTo("another note");
        assertThat(edited.getColor()).isEqualTo(made.getColor());

        onPhone(() -> phone.changeColor(first()));
        assertThat(pullChanges()).isEqualTo(changed(1));
        Annotation recolored = highlightOn(first());
        assertThat(recolored.getId()).isEqualTo(made.getId());
        assertThat(recolored.getColor()).isNotEqualTo(made.getColor());
        assertThat(recolored.getNote()).isEqualTo("another note");

        assertThat(pull()).isEmpty();
    }

    @Test
    void aSecondHighlightComesWithoutTouchingTheFirst() {
        onPhone(() -> highlight(first(), ""));
        link();
        pullChanges();
        Annotation before = highlightOn(first());

        onPhone(() -> highlight(second(), ""));
        assertThat(pullChanges().added()).isEqualTo(1);

        assertThat(highlightOn(second()).getNote()).isNull();
        assertThat(highlightOn(first())).isEqualTo(before);
    }

    /** Both were made by hand before the first sync. */
    @Test
    void aHighlightThatGrimmoryHasAlreadyIsRecognized() {
        MoonPassage passage = first();
        String cfi = converter.toSelection(passage.chapter(), passage.split(), (int) passage.offset(), passage.text().length()).orElseThrow().cfi();
        long id = annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(bookId).cfi(cfi).text(passage.text().replace("\n", ""))
                .color("#FACC15").note("a note from Grimmory").build()).getId();
        timePasses();
        onPhone(() -> highlight(passage, ""));
        link();

        assertThat(pullChanges().added()).as("besides what was in the book on the phone before").isEqualTo(annotations().size() - 1);
        Annotation both = highlightOn(passage);
        assertThat(both.getId()).isEqualTo(id);
        assertThat(both.getNote()).isEqualTo("a note from Grimmory");

        onPhone(() -> phone.editNote(passage, "a note from the phone"));
        assertThat(pullChanges()).as("Moon+ never got the note from Grimmory, so both have changed").isEqualTo(new MoonHighlightChanges(0, 0, 1, 0, 0, 0, List.of()));
        assertThat(highlightOn(passage)).extracting(Annotation::getId, Annotation::getNote).containsExactly(id, "a note from the phone");
    }

    @Test
    void aBookmarkStaysInMoon() {
        onPhone(() -> {
            phone.addBookmark(BOOKMARK);
            bookmarked = true;
        });
        link();
        pull();
        int before = annotations().size();
        assertThat(annotations()).noneMatch(made -> BOOKMARK.equals(made.getNote()) || BOOKMARK.equals(made.getText()));

        onPhone(() -> highlight(first(), ""));
        assertThat(pullChanges().added()).isEqualTo(1);
        assertThat(annotations()).hasSize(before + 1);
        highlightOn(first());
    }

    // ---- Steps ----

    void onPhone(Runnable steps) {
        timePasses();
        MoonFile before = folder.find(MoonFile.notesName(bookFileName())).orElse(null);
        openThere();
        steps.run();
        phone.close();
        assertThat(folder.find(MoonFile.notesName(bookFileName()))).as("Moon+'s own upload").isPresent().get().isNotEqualTo(before);
    }

    private void openThere() {
        phone.open(onPhone);
        if (phone.isPromptShown()) {
            phone.answerPrompt(PromptAnswer.CANCEL);
        }
        phone.readTo(page());
    }

    void highlight(MoonPassage passage, String note) {
        highlighted.add(passage);
        phone.addHighlight(passage, note);
    }

    /** What the only entry says, which is about highlights. */
    MoonHighlightChanges pullChanges() {
        MoonSyncHistoryEntry entry = pullOne();
        assertThat(entry.kind()).isEqualTo(MoonSyncKind.HIGHLIGHTS);
        assertThat(entry.highlights()).isNotNull();
        assertThat(entry.highlights().leftOut()).as("%s", entry.highlights().examples()).isZero();
        return entry.highlights();
    }

    private static MoonHighlightChanges changed(int count) {
        return new MoonHighlightChanges(0, count, 0, 0, 0, 0, List.of());
    }

    List<Annotation> annotations() {
        return annotationService.getAnnotationsForBook(bookId);
    }

    /** Grimmory's only highlight on a passage: with its text, and covering that text in the reader from the same place on. */
    Annotation highlightOn(MoonPassage passage) {
        List<Annotation> there = annotations().stream().filter(made -> HighlightText.key(made.getText()).equals(HighlightText.key(passage.text()))).toList();
        assertThat(there).as("Grimmory's highlights on \"%s\"", passage.text()).hasSize(1);
        Annotation made = there.getFirst();
        assertThat(HighlightText.key(passages.covered(made.getCfi()))).isEqualTo(HighlightText.key(passage.text()));
        assertThat(passages.distance(made.getCfi(), passage.chapter(), passage.split(), passage.offset(), 0)).isPresent();
        return made;
    }
}
