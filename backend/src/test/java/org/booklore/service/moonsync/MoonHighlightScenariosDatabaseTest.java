package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.moonsync.emulator.MoonBook;
import org.booklore.service.moonsync.emulator.MoonPage;
import org.booklore.service.moonsync.emulator.MoonPassage;
import org.booklore.service.moonsync.emulator.MoonReader;
import org.booklore.service.moonsync.emulator.MoonReader.DeleteWay;
import org.booklore.service.moonsync.emulator.MoonReader.PromptAnswer;
import org.booklore.service.moonsync.position.epub.HighlightText;
import org.booklore.service.moonsync.position.epub.Passages;
import org.booklore.service.moonsync.position.epub.SyncedBooks;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Someone highlights in Moon+, and finds the highlights in Grimmory: on the same passage, which is looked up without the code that
 * brought them there ({@link Passages}). And the other way round.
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
    final List<MoonPassage> highlighted = new ArrayList<>();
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
        onPhone = RealPhone.onPhone(bookFileName(), Files.size(book()));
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
        assertThat(pullChanges()).as("Moon+ never got the note from Grimmory, so both have changed").isEqualTo(new MoonHighlightChanges(0, 0, 1, 0, 0, 0, 0, List.of()));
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

    // ---- From Grimmory to the phone: what is changed there has to be there ----

    @Test
    void aHighlightFromGrimmoryIsOnThePhoneAndItsChangesFollow() {
        sendToMoon();
        onPhone(() -> highlight(second(), ""));
        link();
        pull();
        timePasses();
        MoonPassage passage = withoutBlankEnd(first());
        long id = highlightHere(passage, "a note from Grimmory");
        assertThat(sentChanges()).isEqualTo(sent(1, 0));

        onPhone(() -> phone.changeColor(passage));
        assertThat(noteInMoon(passage)).isEqualTo("a note from Grimmory");
        assertThat(pullChanges()).isEqualTo(changed(1));
        assertThat(highlightOn(passage)).extracting(Annotation::getId, Annotation::getNote).containsExactly(id, "a note from Grimmory");

        timePasses();
        annotationService.updateAnnotation(id, UpdateAnnotationRequest.builder().note("another note").build());
        assertThat(sentChanges()).isEqualTo(sent(0, 1));
        onPhone(() -> phone.changeColor(passage));
        assertThat(noteInMoon(passage)).isEqualTo("another note");
        assertThat(pullChanges()).isEqualTo(changed(1));
        assertThat(highlightOn(passage).getNote()).isEqualTo("another note");
        highlightOn(second());
    }

    /** Moon+ then uploads all of its own without it. */
    @Test
    void aHighlightFromGrimmoryIsNotLostWhenTheBookIsOpenOnThePhone() {
        sendToMoon();
        onPhone(() -> highlight(second(), ""));
        link();
        pull();
        MoonPassage passage = withoutBlankEnd(first());
        onPhone(() -> {
            highlightHere(passage, "a note from Grimmory");
            assertThat(sentChanges()).isEqualTo(sent(1, 0));
            phone.editNote(second(), "a note from the phone");
        });
        pull();

        onPhone(() -> phone.changeColor(passage));
        assertThat(noteInMoon(passage)).isEqualTo("a note from Grimmory");
        assertThat(noteInMoon(second())).isEqualTo("a note from the phone");
        pull();
        assertThat(highlightOn(passage).getNote()).isEqualTo("a note from Grimmory");
        assertThat(highlightOn(second()).getNote()).isEqualTo("a note from the phone");
    }

    @Test
    void highlightsWaitUntilMoonHasAFileForThem() {
        sendToMoon();
        timePasses();
        openThere();
        phone.close();
        link();
        // Not the first one: the bookmark can start at the same character.
        MoonPassage passage = withoutBlankEnd(second());
        highlightHere(passage, "a note from Grimmory");
        List<MoonSyncHistoryEntry> waiting = sync();
        assumeTrue(waiting.stream().anyMatch(entry -> entry.result() == MoonSyncResult.NO_MOON_FILE), "The phone has other highlights in the book");
        assertThat(controller.getWarnings().books()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);

        onPhone(() -> {
            phone.addBookmark(BOOKMARK);
            bookmarked = true;
        });
        assertThat(pullOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(controller.getWarnings().books()).isEmpty();

        onPhone(() -> phone.changeColor(passage));
        assertThat(noteInMoon(passage)).isEqualTo("a note from Grimmory");
    }

    /** Grimmory makes Moon+'s highlight file, or makes one usable that only has deleted notes. */
    @Test
    void highlightsNeedNoFileOfMoonsWhenGrimmoryMayMakeIt() {
        makeFilesInMoon();
        timePasses();
        openThere();
        phone.close();
        link();
        MoonPassage passage = withoutBlankEnd(second());
        assumeTrue(folder.find(MoonFile.notesName(onPhone.fileName())).isEmpty() || moonsNotes().stream().allMatch(MoonAnnotationRecord::isDeleted),
                "The phone has other highlights in the book");
        highlightHere(passage, "a note from Grimmory");
        assertThat(sentChanges()).isEqualTo(sent(1, 0));

        assertThatThePhoneGot(passage, first());
    }

    /** The phone has it from Grimmory's catalog, or gets it from there later: the highlight file is there under the name that it has then. */
    @Test
    void highlightsAreInABookThatThePhoneNeverHadOpen() throws IOException {
        // Moon+ doesn't get an AZW3 from the catalog: it can only be copied to the phone, and keeps its name.
        boolean isDownload = SyncedBooks.typeOf(file) != BookFileType.AZW3;
        String downloaded = isDownload ? downloadName() : bookFileName();
        assumeTrue(folder.find(MoonFile.positionName(downloaded)).isEmpty() && folder.find(MoonFile.notesName(downloaded)).isEmpty(), "Moon+ knows the book");
        if (isDownload) {
            nameForDownload();
        }
        onPhone = RealPhone.onPhone(downloaded, Files.size(book()));
        makeFilesInMoon();
        planSyncs();
        if (isDownload) {
            download();
            runPlanned(Duration.ZERO);
        }
        MoonPassage passage = withoutBlankEnd(first());
        highlightHere(passage, "a note from Grimmory");
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertThat(moonsNotes()).hasSize(1);

        assertThatThePhoneGot(passage, second());
    }

    /** Moon+'s record of the deleted one would delete the new one, too. */
    @Test
    void aHighlightCanComeBackWhereOneWasDeletedOnThePhone() {
        sendToMoon();
        onPhone(() -> {
            highlight(first(), "");
            highlight(second(), "");
        });
        link();
        pull();
        onPhone(() -> {
            phone.deleteHighlight(first(), DeleteWay.TRASH_BIN);
            highlighted.remove(first());
        });
        pull();
        annotationService.deleteAnnotation(highlightOn(first()).getId());
        timePasses();
        MoonPassage passage = withoutBlankEnd(first());
        highlightHere(passage, "a note from Grimmory");
        assertThat(sentChanges()).isEqualTo(sent(1, 0));

        onPhone(() -> phone.changeColor(passage));
        assertThat(noteInMoon(passage)).isEqualTo("a note from Grimmory");
    }

    // ---- Deleted on one side ----

    @Test
    void aHighlightDeletedOnThePhoneGoesHereTooAndCanComeBack() {
        bothWithDeletions();
        onPhone(() -> deleteThere(first(), DeleteWay.TRASH_BIN));
        assertThat(pullChanges()).isEqualTo(deletions(1));
        assertThat(isHere(first())).isFalse();
        highlightOn(second());
        timePasses();

        MoonDeletedHighlights.Highlight deleted = controller.getDeletedHighlights(bookId).highlights().getFirst();
        assertThat(controller.restoreHighlight(bookId, deleted.id())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, sent(1, 0)));
        MoonPassage again = withoutBlankEnd(first());
        highlighted.add(again);

        // Moon+'s record of the deleted one would have deleted it again.
        onPhone(() -> phone.changeColor(again));
        assertThat(noteInMoon(again)).isEmpty();
        assertThat(pullChanges()).isEqualTo(changed(1));
        highlightOn(first());
    }

    /** Moon+ forgets what was deleted when the app is stopped, or the book is opened again. Then it only leaves the highlight out. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aHighlightDeletedOnThePhoneGoesHereTooWhenMoonHasForgottenThat(boolean isStopped) {
        bothWithDeletions();
        onPhone(() -> deleteThere(second(), DeleteWay.NOTE_POPUP));
        if (isStopped) {
            phone.forceStop();
        }
        onPhone(() -> phone.changeColor(first()));
        assertThat(moonsNotes()).noneMatch(record -> record.isDeleted() && isOn(second(), record));

        assertThat(pullChanges()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 1, 0, 0, 0, List.of()));

        assertThat(isHere(second())).isFalse();
        highlightOn(first());
    }

    /** Moon+'s file has the new one and the record of the old one, which would delete the new one when the book is opened again. */
    @Test
    void aHighlightDeletedAndMadeAgainOnThePhoneStaysOnBothSides() {
        bothWithDeletions();
        onPhone(() -> {
            deleteThere(first(), DeleteWay.TRASH_BIN);
            highlight(first(), "");
        });
        pull();
        highlightOn(first());

        onPhone(() -> phone.changeColor(second()));

        assertThat(noteInMoon(first())).isEmpty();
        assertThat(pullChanges()).isEqualTo(changed(1));
        highlightOn(first());
    }

    /** With no other upload of Moon+'s in between. */
    @Test
    void aHighlightDeletedAndMadeAgainOnThePhoneCanBeDeletedThereAgain() {
        bothWithDeletions();
        onPhone(() -> {
            deleteThere(first(), DeleteWay.TRASH_BIN);
            highlight(first(), "");
        });
        pull();
        highlightOn(first());

        onPhone(() -> deleteThere(first(), DeleteWay.TRASH_BIN));

        assertThat(pullChanges()).isEqualTo(deletions(1));
        assertThat(isHere(first())).isFalse();
        highlightOn(second());
    }

    /** With Grimmory's sync in between, while the book stays open. Moon+'s record then has an earlier time than the highlight had in its file. */
    @Test
    void aHighlightMadeAgainOnThePhoneCanBeDeletedThereBeforeTheBookIsClosed() {
        bothWithDeletions();
        onPhone(() -> {
            deleteThere(first(), DeleteWay.TRASH_BIN);
            highlight(first(), "");
            timePasses();
            phone.changeColor(first());
            phone.pause();
            pull();
            highlightOn(first());
            phone.resume();
            deleteThere(first(), DeleteWay.TRASH_BIN);
        });

        assertThat(pullChanges()).isEqualTo(deletions(1));
        assertThat(isHere(first())).isFalse();
        highlightOn(second());
    }

    /** Moon+ gets it back from its own file then, which still has it. So it is on both sides until someone deletes it again. */
    @Test
    void aHighlightDeletedOnThePhoneWithoutAnUploadIsBackThereAndStaysHere() {
        bothWithDeletions();
        timePasses();
        openThere();
        phone.deleteHighlight(first(), DeleteWay.TRASH_BIN);
        phone.forceStop();
        assertThat(pull()).isEmpty();
        highlightOn(first());

        onPhone(() -> phone.changeColor(first()));
        assertThat(pullChanges()).isEqualTo(changed(1));
        highlightOn(first());

        onPhone(() -> deleteThere(first(), DeleteWay.TRASH_BIN));
        assertThat(pullChanges()).isEqualTo(deletions(1));
        assertThat(isHere(first())).isFalse();
    }

    @Test
    void aHighlightDeletedHereIsGoneOnThePhone() {
        bothWithDeletions();
        deleteHere(first());
        assertThat(sentChanges()).isEqualTo(deletions(1));
        highlighted.remove(first());

        // Moon+ uploads all that it has.
        onPhone(() -> phone.changeColor(second()));

        assertThat(moonsNotes()).noneMatch(record -> isOn(first(), record));
        assertThat(pullChanges()).isEqualTo(changed(1));
        assertThat(isHere(first())).isFalse();
    }

    /** Moon+ then uploads it once more. */
    @Test
    void aHighlightDeletedHereWhileTheBookIsOpenOnThePhoneIsGoneTheNextTime() {
        bothWithDeletions();
        onPhone(() -> {
            deleteHere(first());
            assertThat(sentChanges()).isEqualTo(deletions(1));
            phone.changeColor(second());
        });
        assertThat(moonsNotes()).anyMatch(record -> record.isHighlight() && isOn(first(), record));
        assertThat(pull()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, changed(1)), tuple(MoonSyncDirection.TO_MOON, deletions(1)));
        assertThat(isHere(first())).isFalse();
        highlighted.remove(first());

        onPhone(() -> phone.changeColor(second()));
        assertThat(moonsNotes()).noneMatch(record -> isOn(first(), record));
    }

    // ---- Steps ----

    void sendToMoon() {
        settings.getHighlights().setToMoon(true);
        saveSettings();
    }

    /**
     * What Moon+ uploads after another highlight was made there is all that it has.
     *
     * @param passage highlighted in Grimmory, with the note "a note from Grimmory"
     */
    private void assertThatThePhoneGot(MoonPassage passage, MoonPassage other) {
        onPhone(() -> highlight(other, ""));
        assertThat(noteInMoon(passage)).isEqualTo("a note from Grimmory");
        assertThat(noteInMoon(other)).isEmpty();
        assertThat(pullChanges().added()).isEqualTo(1);
        assertThat(highlightOn(passage).getNote()).isEqualTo("a note from Grimmory");
        highlightOn(other);
    }

    void makeFilesInMoon() {
        settings.getHighlights().setCreateMoonFiles(true);
        sendToMoon();
    }

    /** Both sides have two highlights, the second one with a note, and everything goes both ways. */
    private void bothWithDeletions() {
        settings.getHighlights().setDeleteInGrimmory(true);
        settings.getHighlights().setDeleteInMoon(true);
        sendToMoon();
        onPhone(() -> {
            highlight(first(), "");
            highlight(second(), "a note from the phone");
        });
        link();
        pull();
        highlightOn(first());
        highlightOn(second());
    }

    void deleteHere(MoonPassage passage) {
        annotationService.deleteAnnotation(highlightOn(passage).getId());
    }

    private void deleteThere(MoonPassage passage, DeleteWay way) {
        phone.deleteHighlight(passage, way);
        highlighted.remove(passage);
    }

    private static MoonHighlightChanges deletions(int count) {
        return new MoonHighlightChanges(0, 0, 0, count, 0, 0, 0, List.of());
    }

    private List<MoonAnnotationRecord> moonsNotes() {
        return MoonAnnotationFile.parse(folder.read(MoonFile.notesName(onPhone.fileName())).orElseThrow()).records();
    }

    private static boolean isOn(MoonPassage passage, MoonAnnotationRecord record) {
        return record.chapter() == passage.chapter() && record.split() == passage.split() && record.offset() == passage.offset();
    }

    private boolean isHere(MoonPassage passage) {
        return annotations().stream().anyMatch(made -> HighlightText.key(made.getText()).equals(HighlightText.key(passage.text())));
    }

    /** What Moon+ gets of a passage that is highlighted in Grimmory. */
    static MoonPassage withoutBlankEnd(MoonPassage passage) {
        return new MoonPassage(passage.chapter(), passage.split(), passage.offset(), passage.text().stripTrailing());
    }

    /** As Grimmory's reader does, whose text has no line breaks between paragraphs. */
    long highlightHere(MoonPassage passage, String note) {
        highlighted.add(passage);
        String cfi = converter.toSelection(passage.chapter(), passage.split(), (int) passage.offset(), passage.text().length()).orElseThrow().cfi();
        return annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(bookId).cfi(cfi).text(passage.text().replace("\n", ""))
                .color("#FACC15").note(note).build()).getId();
    }

    /** What the only entry says, which is about highlights sent to Moon+. */
    MoonHighlightChanges sentChanges() {
        assertThat(sync()).singleElement().satisfies(entry -> {
            assertThat(entry.kind()).isEqualTo(MoonSyncKind.HIGHLIGHTS);
            assertThat(entry.direction()).isEqualTo(MoonSyncDirection.TO_MOON);
        });
        return controller.getBookHistory(bookId, null).entries().getFirst().highlights();
    }

    static MoonHighlightChanges sent(int added, int changed) {
        return new MoonHighlightChanges(added, changed, 0, 0, 0, 0, 0, List.of());
    }

    /** Of the only highlight on a passage in Moon+'s file. */
    private String noteInMoon(MoonPassage passage) {
        List<MoonAnnotationRecord> there = moonsNotes().stream().filter(record -> record.isHighlight() && isOn(passage, record)).toList();
        assertThat(there).as("Moon+'s highlights on \"%s\"", passage.text()).hasSize(1);
        assertThat(there.getFirst().highlightedText()).isEqualTo(passage.text());
        return there.getFirst().noteText();
    }

    void onPhone(Runnable steps) {
        timePasses();
        MoonFile before = folder.find(MoonFile.notesName(onPhone.fileName())).orElse(null);
        openThere();
        steps.run();
        phone.close();
        assertThat(folder.find(MoonFile.notesName(onPhone.fileName()))).as("Moon+'s own upload").isPresent().get().isNotEqualTo(before);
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
        return new MoonHighlightChanges(0, count, 0, 0, 0, 0, 0, List.of());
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
