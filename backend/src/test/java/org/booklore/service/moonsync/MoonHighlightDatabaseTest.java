package org.booklore.service.moonsync;

import org.booklore.model.dto.Annotation;
import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncFailure;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.AnnotationRepository;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.repository.MoonHighlightRepository;
import org.booklore.service.book.AnnotationService;
import org.booklore.service.book.BookFileAttachmentService;
import org.booklore.service.book.BookFileDetachmentService;
import org.booklore.service.moonsync.position.epub.MoonCfiConverter;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Highlights that were made or changed in Moon+ come to Grimmory, in the chapter XII that the phone's captures are from. */
@DatabaseTest
class MoonHighlightDatabaseTest extends MoonSyncDatabaseTest {

    private static final String NOTES = "Ulysses.epub.an";
    private static final int CHAPTER = 15;
    /** Moon+'s own, on the phone of the captures. */
    private static final int BLUE = 1996532479;
    private static final int RED = 0x77FF0000;
    private static final String NAVY = "That\u2019s your glorious British navy";
    private static final String CITIZEN = "says the citizen";

    @Autowired
    private AnnotationRepository annotationRepository;
    @Autowired
    private AnnotationService annotationService;
    @Autowired
    private MoonHighlightRepository highlightRepository;
    @Autowired
    private MoonBookMatchRepository matchRepository;
    @Autowired
    private MoonWarningService warningService;
    @Autowired
    private MoonSyncAll syncAll;
    @Autowired
    private BookFileDetachmentService detachmentService;
    @Autowired
    private BookFileAttachmentService attachmentService;

    private MoonChapterText chapter;

    @BeforeEach
    void onlyHighlights() {
        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        EpubPackage epub = EpubPackage.read(file);
        chapter = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(CHAPTER).orElseThrow(), epub, MoonRenderMode.DEFAULT);
    }

    // ---- New ones ----

    @Test
    void aNewHighlightComesWithItsPlaceTextColourAndNote() {
        moonHas(NOW, highlight(NAVY).withNoteText("Two\nlines, and a blank at the end "));
        link();

        MoonSyncHistoryEntry entry = pullOne();

        assertThat(annotations()).singleElement().satisfies(made -> {
            assertThat(made.getCfi()).isEqualTo(cfiOf(NAVY));
            assertThat(made.getText()).isEqualTo(NAVY);
            assertThat(made.getColor()).isEqualTo("#00AAFF");
            assertThat(made.getStyle()).isEqualTo("highlight");
            assertThat(made.getNote()).isEqualTo("Two\nlines, and a blank at the end ");
            assertThat(made.getChapterTitle()).isEqualTo(converter.chapterTitle(CHAPTER).orElseThrow());
            assertThat(made.getUserId()).isEqualTo(userId);
        });
        assertThat(entry).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note,
                        MoonSyncHistoryEntry::dryRun, MoonSyncHistoryEntry::moonFileName)
                .containsExactly(MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED, null, false, "Ulysses.epub");
        assertThat(entry.highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));
        assertThat(controller.getBookHistory(bookId, null).entries()).first().extracting(MoonSyncHistoryEntry::highlights).isEqualTo(entry.highlights());
    }

    @Test
    void nothingIsDoneTwice() {
        moonHas(NOW, highlight(NAVY));
        link();
        pullOne();
        assertThat(pull()).isEmpty();
        moonHas(SOON, highlight(NAVY)); // the same content, written again
        assertThat(pull()).isEmpty();

        moonHas(LATER_ON, highlight(NAVY), highlight(CITIZEN));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(NAVY, CITIZEN);
    }

    /** Moon+ numbers them anew in every upload, and has them in the order they were changed in. */
    @Test
    void highlightsAreMadeInTheOrderTheyWereMadeInMoon() {
        MoonAnnotationRecord first = at(NOW.minusSeconds(100), highlight(CITIZEN));
        moonHas(NOW, highlight(NAVY), first);
        link();
        pull();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, NAVY);
    }

    @Test
    void moonsStylesAreGrimmorys() {
        moonHas(NOW, styled(highlight(NAVY), "1", "0", "0"), styled(highlight(CITIZEN), "0", "1", "0"), styled(highlight("the bloody"), "0", "0", "1"));
        link();
        pull();

        assertThat(annotations()).extracting(AnnotationEntity::getText, AnnotationEntity::getStyle)
                .containsExactlyInAnyOrder(tuple(NAVY, "underline"), tuple(CITIZEN, "strikethrough"), tuple("the bloody", "squiggly"));
    }

    @Test
    void bookmarksDeletedNotesAndWhatIsNoHighlightAreLeftAlone() {
        MoonAnnotationRecord highlight = highlight(NAVY);
        MoonAnnotationRecord ghost = new MoonAnnotationRecord("3", "Ulysses", "/a", "/a", CHAPTER, 0, 5, 0, BLUE, NOW.toEpochMilli(), "", "one", "two", "0", "0", "0");
        MoonAnnotationRecord deleted = new MoonAnnotationRecord("0", "0", "0", "0", CHAPTER, 0, highlight.offset(), 0, 0, NOW.toEpochMilli(), "", "", "0", "0", "0",
                MoonAnnotationRecord.DELETED_MARKER);
        moonHas(NOW, bookmark("a bookmark"), ghost, deleted);
        link();

        assertThat(pull()).isEmpty();
        assertThat(annotations()).isEmpty();

        moonHas(SOON, bookmark("a bookmark"), ghost, highlight);
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));
    }

    @Test
    void whatCannotBePlacedIsLeftOutWithTheReasonAndStopsNoOther() {
        MoonAnnotationRecord elsewhere = moved(highlight(NAVY).withText("A text that isn\u2019t in the book"), CHAPTER, 0, 10);
        MoonAnnotationRecord nowhere = moved(highlight(NAVY), 99, 0, 10);
        MoonAnnotationRecord tooLong = highlight("the bloody").withNoteText("x".repeat(5001));
        moonHas(NOW, elsewhere, nowhere, tooLong, highlight(CITIZEN));
        link();

        MoonHighlightChanges changes = pullOne().highlights();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN);
        assertThat(changes.added()).isEqualTo(1);
        assertThat(changes.leftOut()).isEqualTo(3);
        assertThat(changes.examples()).containsExactlyInAnyOrder(new LeftOut("A text that isn\u2019t in the book", MoonHighlightProblem.OTHER_TEXT),
                new LeftOut(NAVY, MoonHighlightProblem.NO_PLACE), new LeftOut("the bloody", MoonHighlightProblem.TOO_LONG));
    }

    @Test
    void whenNoneCanBePlacedThatIsWhatItSays() {
        moonHas(NOW, moved(highlight(NAVY), 99, 0, 10));
        link();

        assertThat(pullOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.UNRESOLVABLE);
            assertThat(entry.highlights().leftOut()).isEqualTo(1);
        });
        assertThat(pull()).isEmpty();
        assertThat(warnings()).isEmpty();
    }

    /** The offsets of highlights count characters of the text as Moon+ showed it then. */
    @Test
    void highlightsShowInWhichWayMoonCountsThem() {
        MoonRenderMode untrimmed = new MoonRenderMode(false, false);
        EpubPackage epub = EpubPackage.read(file);
        String shown = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(CHAPTER).orElseThrow(), epub, untrimmed).rendered(0).text();
        int offset = shown.lastIndexOf(CITIZEN);
        assertThat(offset).isNotEqualTo(shown().lastIndexOf(CITIZEN));
        moonHas(NOW, moved(highlight(CITIZEN), CHAPTER, 0, offset));
        link();
        pull();

        assertThat(annotations()).singleElement().satisfies(made -> {
            String text = converter.toSelection(CHAPTER, 0, shown().lastIndexOf(CITIZEN), CITIZEN.length()).orElseThrow().cfi();
            assertThat(made.getCfi()).isEqualTo(text);
        });
    }

    // ---- Changed ones ----

    @Test
    void aChangedNoteColourOrStyleFollows() {
        synced(highlight(NAVY).withNoteText("old"));

        moonHas(SOON, highlight(NAVY).withNoteText("new"));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 0, 0, 0, List.of()));
        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("new", "#00AAFF");

        moonHas(LATER_ON, highlight(NAVY).withNoteText("new").withColor(RED));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("new", "#FF0000");

        moonHas(TOMORROW, styled(highlight(NAVY).withColor(RED), "1", "0", "0"));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getStyle).containsExactly("", "underline");
    }

    @Test
    void aChangeInGrimmoryStaysWhenMoonHasNothingNewAboutIt() {
        synced(highlight(NAVY));
        changeHere("mine", SOON);

        moonHas(LATER_ON, highlight(NAVY), highlight(CITIZEN));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));

        assertThat(annotations().getFirst().getNote()).isEqualTo("mine");
    }

    @Test
    void ofTwoChangesTheNewerOneWins() {
        synced(highlight(NAVY));

        changeHere("mine", SOON);
        moonHas(LATER_ON, at(LATER_ON, highlight(NAVY).withNoteText("the phone's")));
        assertThat(pullOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.APPLIED);
            assertThat(entry.highlights()).isEqualTo(new MoonHighlightChanges(0, 0, 1, 0, 0, 0, List.of()));
        });
        assertThat(only().getNote()).isEqualTo("the phone's");

        moonHas(LATER_ON.plusSeconds(10), at(LATER_ON.plusSeconds(10), highlight(NAVY).withNoteText("the phone's again")));
        changeHere("mine again", TOMORROW);
        assertThat(pullOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
            assertThat(entry.highlights()).isEqualTo(new MoonHighlightChanges(0, 0, 0, 1, 0, 0, List.of()));
        });
        assertThat(only().getNote()).isEqualTo("mine again");

        // Decided: another highlight in Moon+'s file doesn't bring it up again.
        moonHas(TOMORROW.plusSeconds(10), at(LATER_ON.plusSeconds(10), highlight(NAVY).withNoteText("the phone's again")), highlight(CITIZEN));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));
        assertThat(annotations().getFirst().getNote()).isEqualTo("mine again");
    }

    /** Moon+'s file is newer than the change here then, but not that highlight in it. */
    @Test
    void anotherHighlightInMoonDoesNotMakeAnOlderChangeNewer() {
        synced(highlight(NAVY));
        changeHere("mine", LATER_ON);

        moonHas(TOMORROW, at(SOON, highlight(NAVY).withNoteText("the phone's")), at(TOMORROW, highlight(CITIZEN)));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 1, 0, 0, List.of()));

        assertThat(annotations().getFirst().getNote()).isEqualTo("mine");
    }

    /** That is when it was uploaded at the latest. */
    @Test
    void aPhoneWhoseClockIsAheadIsNotAlwaysNewer() {
        synced(highlight(NAVY));
        moonHas(SOON, at(TOMORROW, highlight(NAVY).withNoteText("the phone's")));
        changeHere("mine", LATER_ON);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);
        assertThat(only().getNote()).isEqualTo("mine");
    }

    @Test
    void anotherColourInMoonLeavesTheNoteFromGrimmory() {
        synced(highlight(NAVY));
        changeHere("mine", SOON);

        moonHas(LATER_ON, at(LATER_ON, highlight(NAVY).withColor(RED)));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 0, 0, 0, List.of()));

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#FF0000");
    }

    @Test
    void aNoteThatIsTakenAwayInMoonGoesHereToo() {
        synced(highlight(NAVY).withNoteText("old"));

        moonHas(SOON, at(SOON, highlight(NAVY)));
        pullOne();

        assertThat(only().getNote()).isEmpty();
    }

    @Test
    void theSameChangeOnBothSidesIsNoConflict() {
        synced(highlight(NAVY));
        changeHere("the same", TOMORROW);
        moonHas(SOON, highlight(NAVY).withNoteText("the same"));

        assertThat(pull()).isEmpty();
        assertThat(only().getNote()).isEqualTo("the same");
    }

    /** Deletions are another matter: until they are synced, the highlight stays, and is still known when Moon+ has it again. */
    @Test
    void aHighlightThatIsGoneFromMoonStays() {
        synced(highlight(NAVY));
        moonHas(SOON, highlight(CITIZEN));
        pull();
        assertThat(annotations()).hasSize(2);

        moonHas(LATER_ON, highlight(CITIZEN), highlight(NAVY).withNoteText("back"));
        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 0, 0, 0, List.of()));
        assertThat(annotations()).hasSize(2);
    }

    /** Nobody knows of a deletion in Grimmory yet, so nothing is lost by guessing. */
    @Test
    void aHighlightDeletedInGrimmoryComesBackWithTheNextChangeInMoon() {
        synced(highlight(NAVY));
        annotationService.deleteAnnotation(only().getId());
        assertThat(highlightRepository.findAll()).isEmpty();
        assertThat(pull()).isEmpty();
        assertThat(annotations()).isEmpty();

        moonHas(SOON, highlight(NAVY), highlight(CITIZEN));
        assertThat(pullOne().highlights().added()).isEqualTo(2);
    }

    // ---- Those that both have already ----

    @Test
    void aHighlightAtTheSamePlaceIsUpdatedNotMadeAgain() {
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, YESTERDAY);
        moonHas(NOW, highlight(NAVY).withNoteText("from the phone"));
        link();

        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 0, 0, 0, List.of()));

        assertThat(only()).extracting(AnnotationEntity::getId, AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly(id, "from the phone", "#00AAFF");
        assertThat(known()).extracting(MoonHighlightEntity::getAnnotationId).containsExactly(id);
    }

    @Test
    void highlightsThatWereOnBothSidesArePairedByPlaceAndText() {
        // As readsync has them: up to the blank after the paragraph, and with the full stop that Moon+'s lacks.
        long id = highlightHere(cfiOf(NAVY + ", " + CITIZEN), NAVY + ", " + CITIZEN + ".", "#00AAFF", null, YESTERDAY);
        MoonAnnotationRecord highlight = highlight(NAVY + ", " + CITIZEN);
        moonHas(NOW, highlight);
        link();
        String readsyncs = converter.toSelection(CHAPTER, 0, (int) highlight.offset(), highlight.length() + 1).orElseThrow().cfi();
        transactionTemplate.executeWithoutResult(_ -> annotationRepository.findById(id).orElseThrow().setCfi(readsyncs));

        assertThat(pullOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.ALREADY_THERE);
            assertThat(entry.highlights()).isEqualTo(new MoonHighlightChanges(0, 0, 0, 0, 1, 0, List.of()));
        });
        assertThat(only().getId()).isEqualTo(id);

        moonHas(SOON, highlight.withNoteText("later"));
        pull();
        assertThat(only().getNote()).isEqualTo("later");
    }

    @Test
    void theSameTextSomewhereElseIsAnotherHighlight() {
        int first = shown().indexOf(CITIZEN);
        int last = shown().lastIndexOf(CITIZEN);
        highlightHere(converter.toSelection(CHAPTER, 0, last, CITIZEN.length()).orElseThrow().cfi(), CITIZEN, "#00AAFF", null, YESTERDAY);
        moonHas(NOW, moved(highlight(CITIZEN), CHAPTER, 0, first));
        link();

        assertThat(pullOne().highlights().added()).isEqualTo(1);
        assertThat(annotations()).hasSize(2);
    }

    /** readsync lost them on the way, in either direction. */
    @Test
    void aNoteIsNotLostToAHighlightWithoutOne() {
        highlightHere(cfiOf(NAVY), NAVY, "#00AAFF", "only here", YESTERDAY);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#00AAFF", null, TOMORROW);
        moonHas(NOW, highlight(NAVY), highlight(CITIZEN).withNoteText("only in Moon+"));
        link();

        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 1, 0, 0, List.of()));
        assertThat(annotations()).extracting(AnnotationEntity::getNote).containsExactlyInAnyOrder("only here", "only in Moon+");

        moonHas(LATER_ON, at(LATER_ON, highlight(NAVY).withColor(RED)), highlight(CITIZEN).withNoteText("only in Moon+"));
        pullOne();
        assertThat(annotations()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor)
                .containsExactlyInAnyOrder(tuple("only here", "#FF0000"), tuple("only in Moon+", "#00AAFF"));
    }

    /** The highlights stay in the book that the file was in. */
    @Test
    void aFileThatMovesToAnotherBookBringsThemThere() {
        addAnotherFile(BookFileType.MOBI);
        synced(highlight(NAVY));
        signIn(userId, true);
        long newBook = detachmentService.detachBookFile(bookId, bookFileId, false).newBook().getId();
        controller.pullBook(newBook);
        assertThat(annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(newBook, userId)).extracting(AnnotationEntity::getText).containsExactly(NAVY);
        assertThat(annotations()).hasSize(1);

        moonHas(SOON, at(SOON, highlight(NAVY).withNoteText("later")));
        controller.pullBook(newBook);
        assertThat(annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(newBook, userId)).extracting(AnnotationEntity::getNote).containsExactly("later");
        assertThat(only().getNote()).isNull();

        // Back again, which deletes the other book with its highlights.
        annotationService.deleteAnnotation(only().getId());
        attachmentService.attachBookFiles(bookId, List.of(newBook), false);
        pull();
        assertThat(only().getNote()).isEqualTo("later");
    }

    @Test
    void thoseThatCanBeSeveralAreLeftOut() {
        MoonAnnotationRecord highlight = highlight(NAVY);
        int offset = (int) highlight.offset();
        highlightHere(converter.toSelection(CHAPTER, 0, offset, NAVY.length() + 1).orElseThrow().cfi(), NAVY, "#00AAFF", null, YESTERDAY);
        highlightHere(converter.toSelection(CHAPTER, 0, offset - 1, NAVY.length() + 1).orElseThrow().cfi(), NAVY, "#00AAFF", null, YESTERDAY);
        moonHas(NOW, highlight, highlight(CITIZEN));
        link();

        assertThat(pullOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 1, List.of(new LeftOut(NAVY, MoonHighlightProblem.AMBIGUOUS))));
        assertThat(annotations()).hasSize(3);
    }

    /** Moon+ can have a second one that also takes in the line break before, which Grimmory's reader can't tell from the first. */
    @Test
    void ofTwoHighlightsAtOnePlaceGrimmoryHasOne() {
        int paragraph = shown().indexOf("\n", 2000) + 1;
        String text = shown().substring(paragraph, paragraph + 12);
        MoonAnnotationRecord highlight = moved(highlight(NAVY).withText(text), CHAPTER, 0, paragraph);
        MoonAnnotationRecord withBreak = moved(highlight(NAVY).withText("<BR>" + text), CHAPTER, 0, paragraph - 1);
        moonHas(NOW, at(NOW.minusSeconds(5), highlight), withBreak);
        link();

        assertThat(pullOne().highlights()).satisfies(changes -> {
            assertThat(changes.added()).isEqualTo(1);
            assertThat(changes.examples()).extracting(LeftOut::problem).containsExactly(MoonHighlightProblem.SAME_PLACE);
        });
        assertThat(only().getText()).isEqualTo(text);
    }

    @Test
    void anotherUsersHighlightsAreNotTouched() {
        long theirs = annotationService.createAnnotation(otherUserId, CreateAnnotationRequest.builder().bookId(bookId).cfi(cfiOf(NAVY)).text(NAVY).build()).getId();
        moonHas(NOW, highlight(NAVY).withNoteText("mine"));
        link();
        signIn(otherUserId, true); // an admin who opens the page

        assertThat(pullOne().highlights().added()).isEqualTo(1);

        assertThat(annotationRepository.findById(theirs).orElseThrow().getNote()).isNull();
        assertThat(annotations()).extracting(AnnotationEntity::getNote).containsExactly("mine");
    }

    // ---- When, and for which file ----

    @Test
    void nothingComesWhileTheSwitchIsOffOrTheBookIsClosedToTheUser() {
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        moonHas(NOW, highlight(NAVY));
        link();
        assertThat(pull()).isEmpty();
        assertThat(sync()).isEmpty();
        assertThat(controller.getReaderSync(bookId, bookFileId)).isEqualTo(new MoonReaderSync(false, 3, false));
        assertThat(controller.pullHighlights(bookId, bookFileId)).isEmpty();
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::synced).containsExactly(false);

        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::synced).containsExactly(true);
        signIn(otherUserId, false);
        assertThat(pull()).isEmpty();
        assertThat(annotations()).isEmpty();
    }

    @Test
    void theReaderBringsThemWithoutProgressBeingSynced() {
        moonHas(NOW, highlight(NAVY));
        link();
        assertThat(controller.getReaderSync(bookId, bookFileId)).isEqualTo(new MoonReaderSync(false, 3, true));

        assertThat(controller.pullHighlights(bookId, bookFileId)).extracting(MoonSyncHistoryEntry::kind).containsExactly(MoonSyncKind.HIGHLIGHTS);
        assertThat(annotations()).hasSize(1);
        assertThat(controller.pullHighlights(bookId, bookFileId)).isEmpty();
    }

    @Test
    void progressAndHighlightsComeTogether() {
        settings.getProgress().setEnabled(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        moonHas(NOW, highlight(NAVY));
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncKind.PROGRESS, MoonSyncResult.APPLIED), tuple(MoonSyncKind.HIGHLIGHTS, MoonSyncResult.APPLIED));
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void ofABooksFilesOnlyOneBringsHighlights() throws IOException {
        String second = "Ulysses (2).epub";
        Files.copy(file, directory.resolve(second));
        long secondId = addFile(second, BookFileType.EPUB);
        moonHas("Ulysses.epub", NOW, highlight(NAVY));
        moonHas(second, NOW, highlight(CITIZEN));
        link();
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::bookFileId, MoonBookLink::synced)
                .containsExactly(tuple(bookFileId, true), tuple(secondId, false));

        pull();
        assertThat(controller.pullHighlights(bookId, secondId)).isEmpty();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(NAVY);
    }

    /** The primary file is a MOBI then. */
    @Test
    void theFirstEpubBringsThemWhenThePrimaryFileIsNone() throws IOException {
        transactionTemplate.executeWithoutResult(_ -> em.find(LibraryEntity.class, libraryId).setFormatPriority(List.of(BookFileType.MOBI)));
        addAnotherFile(BookFileType.MOBI);
        String second = "Ulysses (2).epub";
        Files.copy(file, directory.resolve(second));
        addFile(second, BookFileType.EPUB);
        moonHas("Ulysses.epub", NOW, highlight(NAVY));
        moonHas(second, NOW, highlight(CITIZEN));
        link();

        pull();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(NAVY);
    }

    @Test
    void syncAllBringsThemWithoutProgressBeingSynced() {
        moonHas(NOW, highlight(NAVY));

        syncAll();

        assertThat(annotations()).hasSize(1);
    }

    @Test
    void turningThemOnSyncsEveryBook() {
        settings.getHighlights().setToGrimmory(false);
        settings.getProgress().setEnabled(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        moonHas(NOW, highlight(NAVY));
        syncAll();
        assertThat(annotations()).isEmpty();

        settings.getHighlights().setToGrimmory(true);
        signIn(userId, true);
        controller.saveSettings(settings);
        awaitSyncAll();

        assertThat(annotations()).hasSize(1);
    }

    /** Its highlights are at other places, or in another book. */
    @Test
    void anotherFileInMoonStartsAnew() {
        moonHas("Ulysses_2.epub", NOW, highlight(NAVY));
        link();
        pull();
        assertThat(known()).hasSize(1);

        moonHas("Ulysses.epub", SOON, highlight(NAVY).withNoteText("another copy"));
        link();
        assertThat(known()).isEmpty();
        assertThat(pullOne().moonFileName()).isEqualTo("Ulysses.epub");

        assertThat(only().getNote()).isEqualTo("another copy");
        assertThat(known()).hasSize(1);
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldDo() {
        highlightHere(cfiOf(NAVY), NAVY, "#00AAFF", null, YESTERDAY);
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonHas(NOW, highlight(NAVY), highlight(CITIZEN));
        link();

        MoonSyncHistoryEntry entry = pullOne();
        assertThat(entry.dryRun()).isTrue();
        assertThat(entry.highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 1, 0, List.of()));
        assertThat(annotations()).hasSize(1);
        assertThat(known()).isEmpty();
        pull();
        assertThat(controller.getBookHistory(bookId, null).entries()).as("it says so once").hasSize(1);

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(pullOne().highlights()).isEqualTo(entry.highlights());
        assertThat(annotations()).hasSize(2);
    }

    // ---- What goes wrong ----

    @Test
    void aFileThatCannotBeUnderstoodIsAWarningUntilOneCan() {
        store.write(NOTES, "no highlights".getBytes(UTF_8));
        link();

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::result).containsExactly(MoonSyncKind.HIGHLIGHTS, MoonSyncResult.UNREADABLE);
        assertThat(warnings()).extracting(MoonSyncWarning::kind, MoonSyncWarning::result)
                .containsExactly(tuple(MoonWarningKind.HIGHLIGHTS_FAILED, MoonSyncResult.UNREADABLE));
        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_FAILED.getPath()),
                eq(new MoonSyncFailure("Ulysses", MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.UNREADABLE, null, "Ulysses.epub")));

        moonHas(SOON, highlight(NAVY));
        pull();
        assertThat(warnings()).isEmpty();
    }

    /** One about progress says nothing while only highlights are synced, and the other way round. */
    @Test
    void warningsAreOnlyShownForWhatIsSynced() {
        store.write(NOTES, "no highlights".getBytes(UTF_8));
        link();
        pull();
        settings.getProgress().setEnabled(true);
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        assertThat(warnings()).isEmpty();
        store.write("Ulysses.epub.po", "half a pos".getBytes(UTF_8));
        pull();
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.PULL_FAILED);

        settings.getProgress().setEnabled(false);
        settings.getHighlights().setToGrimmory(true);
        saveSettings();

        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_FAILED);
    }

    @Test
    void aFolderThatCannotBeReachedIsSaidOnce() {
        settings.getProgress().setEnabled(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        moonHas(NOW, highlight(NAVY));
        link();
        factory().failure = Problem.UNREACHABLE;

        assertThat(pull()).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::problem).containsExactly(tuple(MoonSyncKind.PROGRESS, Problem.UNREACHABLE));
        assertThat(controller.pullHighlights(bookId, bookFileId)).extracting(MoonSyncHistoryEntry::problem).containsExactly(Problem.UNREACHABLE);
        verify(messaging, never()).convertAndSendToUser(any(), eq(Topic.MOON_SYNC_FAILED.getPath()),
                eq(new MoonSyncFailure("Ulysses", MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.FAILED, Problem.UNREACHABLE, "Ulysses.epub")));
        factory().failure = null;

        pull();
        assertThat(annotations()).hasSize(1);
        assertThat(controller.getWarnings().general()).isEmpty();
        assertThat(warnings()).isEmpty();
    }

    /** It can be missing only just now. */
    @Test
    void aBookThatCannotBeReadIsTriedAgain() throws IOException {
        moonHas(NOW, highlight(NAVY));
        link();
        Files.delete(file);

        assertThat(pullOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncResult.FAILED, null, null);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_FAILED);

        restoreBook();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(warnings()).isEmpty();
    }

    /** While the book is read, which takes a moment. */
    @Test
    void aChangeInGrimmoryDuringTheSyncIsNotWrittenOver() {
        synced(highlight(NAVY));
        moonHas(SOON, at(SOON, highlight(NAVY).withNoteText("the phone's")), highlight(CITIZEN));
        AtomicInteger looks = new AtomicInteger();

        assertThat(pullWhile(() -> {
            if (looks.getAndIncrement() == 0) {
                changeHere("mine", LATER_ON);
            }
        })).singleElement().extracting(MoonSyncHistoryEntry::highlights).isEqualTo(new MoonHighlightChanges(1, 0, 0, 1, 0, 0, List.of()));

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(NAVY, CITIZEN);
        assertThat(annotations().getFirst().getNote()).isEqualTo("mine");
    }

    @Test
    void highlightsThatKeepChangingAreLeftToTheNextSync() {
        synced(highlight(NAVY));
        moonHas(SOON, highlight(NAVY), highlight(CITIZEN));
        AtomicInteger looks = new AtomicInteger();

        assertThat(pullWhile(() -> changeHere("mine " + looks.incrementAndGet(), LATER_ON))).isEmpty();
        assertThat(annotations()).hasSize(1);

        assertThat(pullOne().highlights().added()).isEqualTo(1);
    }

    // ---- Steps ----

    /** @param meanwhile happens after each time that the sync has looked at Grimmory's highlights */
    private List<MoonSyncHistoryEntry> pullWhile(Runnable meanwhile) {
        MoonHighlightRepository changing = mock(MoonHighlightRepository.class, delegatesTo(highlightRepository));
        doAnswer(call -> {
            List<MoonHighlightEntity> known = highlightRepository.findByMatchId(call.getArgument(0));
            CompletableFuture.runAsync(meanwhile).get(30, TimeUnit.SECONDS); // in a transaction of its own
            return known;
        }).when(changing).findByMatchId(any());
        MoonLinkedFile link = linkService.filesToSync(bookId, settings).getFirst();
        return new MoonHighlightService(storeFactory, matchRepository, changing, annotationService, history, warningService, transactionTemplate).pull(link, settings);
    }

    /** Moon+'s highlight, and Grimmory has it, too. */
    private void synced(MoonAnnotationRecord highlight) {
        moonHas(NOW, highlight);
        link();
        assertThat(pullOne().highlights().added()).isEqualTo(1);
        updatedAt(only().getId(), NOW);
    }

    private void moonHas(Instant at, MoonAnnotationRecord... records) {
        moonHas(bookFileName(), at, records);
    }

    private void moonHas(String moonFileName, Instant at, MoonAnnotationRecord... records) {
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

    private String shown() {
        return chapter.rendered(0).text();
    }

    /** On the first place in the chapter that has the text. */
    private MoonAnnotationRecord highlight(String text) {
        int offset = shown().indexOf(text);
        assertThat(offset).as(text).isPositive();
        return new MoonAnnotationRecord("1", "Ulysses", "/sdcard/Books/Ulysses.epub", "/sdcard/books/ulysses.epub", CHAPTER, 0, offset, text.length(), BLUE,
                NOW.toEpochMilli(), "", "", text, "0", "0", "0");
    }

    private static MoonAnnotationRecord moved(MoonAnnotationRecord one, int chapter, int split, long offset) {
        return new MoonAnnotationRecord(one.id(), one.filename(), one.path(), one.lowerPath(), chapter, split, offset, one.highlightedText().length(), one.color(),
                one.time(), one.bookmark(), one.note(), one.text(), one.underline(), one.strikethrough(), one.bak());
    }

    private static MoonAnnotationRecord at(Instant time, MoonAnnotationRecord one) {
        return new MoonAnnotationRecord(one.id(), one.filename(), one.path(), one.lowerPath(), one.chapter(), one.split(), one.offset(), one.length(), one.color(),
                time.toEpochMilli(), one.bookmark(), one.note(), one.text(), one.underline(), one.strikethrough(), one.bak());
    }

    private static MoonAnnotationRecord styled(MoonAnnotationRecord one, String underline, String strikethrough, String squiggly) {
        return new MoonAnnotationRecord(one.id(), one.filename(), one.path(), one.lowerPath(), one.chapter(), one.split(), one.offset(), one.length(), one.color(),
                one.time(), one.bookmark(), one.note(), one.text(), underline, strikethrough, squiggly);
    }

    private static MoonAnnotationRecord bookmark(String name) {
        return new MoonAnnotationRecord("2", "Ulysses.epub", "/a", "/a", CHAPTER, 0, 0, 0, BLUE, NOW.toEpochMilli(), name, "", "", "0", "0", "0");
    }

    private String cfiOf(String text) {
        return converter.toSelection(CHAPTER, 0, shown().indexOf(text), text.length()).map(MoonCfiConverter.ReaderSelection::cfi).orElseThrow();
    }

    /** Made in Grimmory's reader. */
    private long highlightHere(String cfi, String text, String color, String note, Instant at) {
        Annotation made = annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(bookId).cfi(cfi).text(text).color(color).note(note).build());
        updatedAt(made.getId(), at);
        return made.getId();
    }

    private void changeHere(String note, Instant at) {
        long id = annotations().getFirst().getId();
        annotationService.updateAnnotation(userId, id, UpdateAnnotationRequest.builder().note(note).build());
        updatedAt(id, at);
    }

    private void updatedAt(long id, Instant at) {
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE AnnotationEntity a SET a.updatedAt = :at WHERE a.id = :id")
                .setParameter("at", LocalDateTime.ofInstant(at, ZoneId.systemDefault())).setParameter("id", id).executeUpdate());
    }

    /** The linked user's, in the order they were made. */
    private List<AnnotationEntity> annotations() {
        return annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(bookId, userId).stream()
                .sorted(Comparator.comparing(AnnotationEntity::getId)).toList();
    }

    private AnnotationEntity only() {
        assertThat(annotations()).hasSize(1);
        return annotations().getFirst();
    }

    private List<MoonHighlightEntity> known() {
        return highlightRepository.findAll();
    }

    /** About single books, for the linked user. */
    private List<MoonSyncWarning> warnings() {
        return controller.getWarnings().books();
    }

    private void syncAll() {
        signIn(userId, true);
        controller.syncAll();
        awaitSyncAll();
        signIn(userId, false);
    }

    private void awaitSyncAll() {
        Instant until = Instant.now().plusSeconds(60);
        while (syncAll.last().running() && Instant.now().isBefore(until)) {
            Thread.onSpinWait();
        }
        assertThat(syncAll.last().running()).isFalse();
    }
}
