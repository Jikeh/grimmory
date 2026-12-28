package org.booklore.service.moonsync;

import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncFailure;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncNote;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.service.event.ReadingSessionEndedEvent;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.epub.MoonRendered;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.zip.DeflaterOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Highlights that were made or changed in Grimmory go into Moon+'s highlight file. */
@DatabaseTest
class MoonHighlightSendingDatabaseTest extends HighlightSyncDatabaseTest {

    private static final String BLOODY = "the bloody";

    @BeforeEach
    void bothWays() {
        settings.getHighlights().setToMoon(true);
        saveSettings();
    }

    // ---- New ones ----

    @Test
    void aNewHighlightIsAddedWithItsPlaceTextColourAndNote() {
        moonHas(NOW, highlight(CITIZEN), bookmark("a bookmark"));
        link();
        pull();
        String before = notes().toText();

        highlightHere(cfiOf(NAVY), NAVY, "#facc15", "Two\nlines, and a blank at the end ", SOON);
        MoonSyncHistoryEntry entry = syncOne();

        assertThat(notes().toText()).as("all else is as Moon+ wrote it").startsWith(before);
        MoonAnnotationRecord expected = highlight(NAVY);
        assertThat(notes().records()).hasSize(3).last().satisfies(sent -> {
            assertThat(sent.isAtSamePlaceAs(expected)).isTrue();
            assertThat(sent.length()).isEqualTo(NAVY.length());
            assertThat(sent.text()).isEqualTo(NAVY);
            assertThat(sent.color()).isEqualTo(0x77FACC15);
            assertThat(sent.noteText()).isEqualTo("Two\nlines, and a blank at the end ");
            assertThat(sent.time()).isEqualTo(SOON.getEpochSecond() * 1000);
            assertThat(sent.filename()).isEqualTo("Ulysses");
            assertThat(sent.path()).isEqualTo(expected.path());
            assertThat(sent.lowerPath()).isEqualTo(expected.lowerPath());
            assertThat(notes().records()).filteredOn(record -> record.id().equals(sent.id())).hasSize(1);
        });
        assertThat(entry).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note,
                        MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, null, sent(1, 0));
        assertThat(controller.getBookHistory(bookId, null).entries()).first().extracting(MoonSyncHistoryEntry::id).isEqualTo(entry.id());
    }

    /** Neither by the file that Grimmory wrote itself, nor by Moon+'s next one that has it. */
    @Test
    void whatWasSentDoesNotComeBack() {
        sent(NAVY, SOON);
        MoonFile written = notesFile();

        assertThat(sync()).isEmpty();
        assertThat(pull()).isEmpty();
        assertThat(notesFile()).isEqualTo(written);

        moonUploads(LATER_ON, notes().records().toArray(MoonAnnotationRecord[]::new));
        assertThat(sync()).isEmpty();
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, NAVY);
        assertThat(known()).hasSize(2).allMatch(one -> one.getSent() == null);
    }

    @Test
    void grimmorysStylesAreMoons() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        style(highlightHere(cfiOf(NAVY), NAVY, "#FF0000", null, NOW), "underline");
        style(highlightHere(cfiOf(CITIZEN), CITIZEN, "#FF0000", null, NOW), "strikethrough");
        style(highlightHere(cfiOf(BLOODY), BLOODY, "#FF0000", null, NOW), "squiggly");
        syncOne();

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text, MoonAnnotationRecord::underline, MoonAnnotationRecord::strikethrough,
                MoonAnnotationRecord::bak, MoonAnnotationRecord::color).containsExactly(tuple(NAVY, "1", "0", "0", 0xFFFF0000), tuple(CITIZEN, "0", "1", "0", 0xFFFF0000),
                tuple(BLOODY, "0", "0", "1", 0xFFFF0000));
        assertThat(sync()).isEmpty();
    }

    /** A bookmark is all that Moon+ needs to make its file, and says how the phone calls the book. */
    @Test
    void theFirstHighlightCanFollowABookmark() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));

        assertThat(notes().records()).extracting(MoonAnnotationRecord::kind).containsExactly(MoonAnnotationRecord.Kind.BOOKMARK, MoonAnnotationRecord.Kind.HIGHLIGHT);
        assertThat(notes().highlights().getFirst().filename()).isEqualTo("Ulysses.epub");
    }

    /** One bad one doesn't keep back the others. */
    @Test
    void whatHasNoPlaceInMoonIsLeftOutWithTheReason() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        highlightHere(cfiOf(NAVY), "A text that isn\u2019t there", "#FACC15", null, NOW);
        highlightHere("epubcfi(/6/998!/4/2,/1:0,/1:5)", BLOODY, "#FACC15", null, NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);

        MoonHighlightChanges changes = syncOne().highlights();

        assertThat(changes).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 2, List.of(new LeftOut("A text that isn\u2019t there", MoonHighlightProblem.OTHER_TEXT),
                new LeftOut(BLOODY, MoonHighlightProblem.NO_PLACE))));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
        assertThat(sync()).as("they aren't tried again until something changes").isEmpty();
        assertThat(warnings()).isEmpty();
    }

    /** They were made by hand on both sides. */
    @Test
    void aHighlightThatMoonHasAlreadyIsNotAddedAgain() {
        highlightHere(cfiOf(NAVY), NAVY, "#00AAFF", null, YESTERDAY);
        moonHas(NOW, highlight(NAVY));
        link();
        MoonFile before = notesFile();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.ALREADY_THERE));
        assertThat(notesFile()).isEqualTo(before);
    }

    @Test
    void oneThatCanBeSeveralOfGrimmorysIsNotSentEither() {
        MoonAnnotationRecord highlight = highlight(NAVY);
        int offset = (int) highlight.offset();
        highlightHere(converter.toSelection(CHAPTER, 0, offset, NAVY.length() + 1).orElseThrow().cfi(), NAVY, "#00AAFF", null, YESTERDAY);
        highlightHere(converter.toSelection(CHAPTER, 0, offset - 1, NAVY.length() + 1).orElseThrow().cfi(), NAVY, "#00AAFF", null, YESTERDAY);
        moonHas(NOW, highlight);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, entry -> entry.highlights().leftOut())
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, 1), tuple(MoonSyncDirection.TO_MOON, 2));
        assertThat(notes().records()).hasSize(1);
    }

    /** readsync lost notes on the way. */
    @Test
    void aNoteThatOnlyGrimmoryHasGoesToTheHighlightInMoon() {
        highlightHere(cfiOf(NAVY), NAVY, "#00AAFF", "only here", YESTERDAY);
        moonHas(NOW, highlight(NAVY));
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(notes().records()).singleElement().extracting(MoonAnnotationRecord::noteText).isEqualTo("only here");

        // The phone hadn't seen it, and uploads its old one again.
        moonHas(LATER_ON, highlight(NAVY), highlight(CITIZEN));
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(0, 1)));
        assertThat(annotations().getFirst().getNote()).isEqualTo("only here");
        assertThat(in(NAVY).noteText()).isEqualTo("only here");
    }

    // ---- Changed ones ----

    @Test
    void aChangedNoteColourOrStyleFollows() {
        MoonAnnotationRecord moons = highlight(CITIZEN).withColor(0x55112233).withNoteText("old");
        moonHas(NOW, moons, highlight(NAVY));
        link();
        pull();
        long id = annotations().stream().filter(one -> one.getText().equals(CITIZEN)).findFirst().orElseThrow().getId();

        changeHere(id, UpdateAnnotationRequest.builder().note("new").build(), SOON);
        assertThat(syncOne().highlights()).isEqualTo(sent(0, 1));
        assertThat(in(CITIZEN)).usingRecursiveComparison().ignoringFields("id").isEqualTo(moons.withNoteText("new").withTime(SOON.getEpochSecond() * 1000));
        assertThat(notes().records()).as("in its place in the file").extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, NAVY);

        changeHere(id, UpdateAnnotationRequest.builder().color("#FF0000").build(), LATER_ON);
        syncOne();
        assertThat(in(CITIZEN)).extracting(MoonAnnotationRecord::color, MoonAnnotationRecord::noteText).as("as see-through as before").containsExactly(0x55FF0000, "new");

        changeHere(id, UpdateAnnotationRequest.builder().style("underline").note("").build(), TOMORROW);
        syncOne();
        assertThat(in(CITIZEN)).extracting(MoonAnnotationRecord::underline, MoonAnnotationRecord::color, MoonAnnotationRecord::note).containsExactly("1", 0xFFFF0000, "");
        assertThat(sync()).isEmpty();
    }

    /** Moon+ has no other line breaks, and takes a written out one for one. */
    @Test
    void aNoteThatMoonStoresInAnotherWayIsSentOnce() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "one\r\ntwo<BR>three", NOW);
        syncOne();
        assertThat(in(NAVY).noteText()).isEqualTo("one\ntwo\nthree");
        moonUploads(LATER_ON, in(NAVY), highlight(CITIZEN));

        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));
        assertThat(annotations().getFirst().getNote()).isEqualTo("one\r\ntwo<BR>three");
    }

    @Test
    void ofTwoChangesTheNewerOneEndsUpOnBothSides() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("mine", LATER_ON);
        moonHas(TOMORROW, at(SOON, highlight(NAVY).withNoteText("the phone's")));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.GRIMMORY_NEWER), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(in(NAVY).noteText()).isEqualTo("mine");
        assertThat(only().getNote()).isEqualTo("mine");
    }

    /** The note is one thing, and the colour another. */
    @Test
    void changesToDifferentThingsMeet() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("mine", SOON);
        moonHas(LATER_ON, at(LATER_ON, highlight(NAVY).withColor(RED)));

        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("mine", RED);
    }

    // ---- The phone hasn't seen it yet ----

    /** It uploads all of its own when the book was open there meanwhile, or couldn't reach Drive. */
    @Test
    void aHighlightThatThePhoneWroteOverIsSentAgain() {
        sent(NAVY, SOON);
        moonHas(LATER_ON, highlight(CITIZEN), highlight(BLOODY));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(1, 0)));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY, NAVY);
        assertThat(annotations()).hasSize(3);
    }

    /** Deletions are another matter: until they are synced it stays here, but isn't sent again. */
    @Test
    void aHighlightThatThePhoneHadAndDeletedIsNotSentAgain() {
        sent(NAVY, SOON);
        moonUploads(LATER_ON, notes().records().toArray(MoonAnnotationRecord[]::new));
        assertThat(sync()).isEmpty();
        moonHas(TOMORROW, highlight(CITIZEN), highlight(BLOODY));
        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY);
        assertThat(annotations()).hasSize(3);
    }

    /** The first file of the phone's after it got the highlight says that it is deleted. */
    @ParameterizedTest
    @ValueSource(strings = {"", "a note", "a note\nof more\nlines"})
    void aHighlightThatWasDeletedOnThePhoneRightAwayIsNotSentAgain(String note) {
        moonHas(NOW, highlight(CITIZEN));
        link();
        pull();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", note, SOON);
        syncOne();
        // Moon+ writes the lines of its note as they are.
        String record = lines(deleted(in(NAVY)).withRawNote(note));
        moonHas(LATER_ON, highlight(CITIZEN));
        store.write(NOTES, zipped(notes().toText() + "#\n" + record));

        assertThat(sync()).isEmpty();
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);

        moonHas(TOMORROW, highlight(CITIZEN), highlight(BLOODY));
        sync();
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY);
    }

    @Test
    void aChangeThatThePhoneWroteOverIsSentAgain() {
        moonHas(NOW, highlight(NAVY).withNoteText("old"));
        link();
        pull();
        changeHere("new", SOON);
        syncOne();

        moonHas(LATER_ON, highlight(NAVY).withNoteText("old"), highlight(CITIZEN));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(0, 1)));
        assertThat(in(NAVY).noteText()).isEqualTo("new");
        assertThat(annotations().getFirst().getNote()).isEqualTo("new");
    }

    @Test
    void aChangeOnThePhoneAfterOneThatItHasNotSeenWins() {
        moonHas(NOW, highlight(NAVY).withNoteText("old"));
        link();
        pull();
        changeHere("new", SOON);
        syncOne();

        moonHas(TOMORROW, at(LATER_ON, highlight(NAVY).withNoteText("the phone's")));

        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 1, 0, 0, 0, 0, List.of()));
        assertThat(only().getNote()).isEqualTo("the phone's");
        assertThat(in(NAVY).noteText()).isEqualTo("the phone's");
    }

    /** Then neither can have been made in view of the other, and only their times say which one is to stay. */
    @Test
    void aChangeOnThePhoneBeforeOneThatItHasNotSeenLoses() {
        moonHas(NOW, highlight(NAVY).withNoteText("old"));
        link();
        pull();
        changeHere("new", LATER_ON);
        syncOne();

        moonHas(TOMORROW, at(SOON, highlight(NAVY).withNoteText("the phone's")));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(0, 0, 0, 1, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(0, 1)));
        assertThat(in(NAVY).noteText()).isEqualTo("new");
    }

    /** Someone highlighted the same passage there before the phone saw the one from here. */
    @Test
    void aNoteIsNotLostToAHighlightThatThePhoneMadeMeanwhile() {
        moonHas(NOW, highlight(CITIZEN));
        link();
        pull();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "mine", LATER_ON);
        syncOne();

        moonHas(TOMORROW, highlight(CITIZEN), at(SOON, highlight(NAVY)));
        sync();

        assertThat(annotations().getLast().getNote()).isEqualTo("mine");
        assertThat(in(NAVY).noteText()).isEqualTo("mine");
    }

    /** A highlight of its own again, but the later one this time, and in the same colour. */
    @Test
    void aNoteIsNotLostToALaterHighlightWithoutOneEither() {
        moonHas(NOW, highlight(CITIZEN));
        link();
        pull();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "mine", SOON);
        syncOne();

        moonHas(TOMORROW, highlight(CITIZEN), at(LATER_ON, highlight(NAVY).withColor(0x77FACC15)));
        sync();

        assertThat(annotations().getLast().getNote()).isEqualTo("mine");
        assertThat(in(NAVY).noteText()).isEqualTo("mine");
    }

    @Test
    void aNewColourOnThePhoneLeavesANoteAloneThatItHasNotSeen() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("mine", SOON);
        syncOne();

        moonHas(TOMORROW, at(LATER_ON, highlight(NAVY).withColor(RED)));
        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("mine", RED);
    }

    @Test
    void aNewNoteOnThePhoneLeavesAColourAloneThatItHasNotSeen() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere(only().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), SOON);
        syncOne();

        moonHas(TOMORROW, at(LATER_ON, highlight(NAVY).withNoteText("the phone's")));
        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("the phone's", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", RED);
    }

    /** It took over the first note, and has the book open while the second one is sent. */
    @Test
    void aNoteThatThePhoneGotBeforeTheLastOneIsNotTakenForItsOwn() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("first", SOON);
        syncOne();
        MoonAnnotationRecord first = in(NAVY);
        changeHere("second", LATER_ON);
        syncOne();

        moonHas(TOMORROW, at(LATER_ON.plusSeconds(60), first.withColor(RED)));
        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("second", "#FF0000");
        assertThat(in(NAVY).noteText()).isEqualTo("second");
    }

    /** Moon+ uploads nothing when it only takes a note over, so its first file afterwards is like the one before the note. */
    @Test
    void aNoteThatWasDeletedOnThePhoneRightAwayIsGoneHereToo() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("mine", SOON);
        syncOne();

        moonUploads(TOMORROW, at(LATER_ON, in(NAVY).withNoteText("")));
        sync();

        assertThat(only().getNote()).isNullOrEmpty();
        assertThat(in(NAVY).noteText()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    /** The phone hasn't seen the note, and what it has is like before both. */
    @Test
    void anOldColourThatThePhoneGoesBackToLeavesANoteAloneThatItHasNotSeen() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere(only().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), SOON);
        syncOne();
        changeHere("mine", LATER_ON);
        syncOne();

        moonHas(TOMORROW.plusSeconds(60), at(TOMORROW, highlight(NAVY)));
        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#00AAFF");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("mine", BLUE);
    }

    /** What Grimmory can't take over isn't lost to what it sends. */
    @Test
    void aNoteThatIsTooLongForGrimmoryStaysInMoon() {
        String tooLong = "n".repeat(5001);
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        moonHas(SOON, at(SOON, highlight(NAVY).withNoteText(tooLong)));
        changeHere(only().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), LATER_ON);
        sync();
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly(tooLong, RED);

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, TOMORROW);
        sync();

        assertThat(in(NAVY).noteText()).isEqualTo(tooLong);
    }

    @Test
    void aColourFromThePhoneOutlastsANoteThatWasWrittenHereLater() {
        sent(NAVY, SOON);
        MoonAnnotationRecord onThePhone = in(NAVY);
        changeHere(annotations().getLast().getId(), UpdateAnnotationRequest.builder().note("mine").build(), TOMORROW);
        syncOne();

        moonHas(TOMORROW.plusSeconds(60), highlight(CITIZEN), at(LATER_ON, onThePhone.withColor(RED)));
        sync();

        assertThat(annotations().getLast()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("mine", RED);
    }

    /** @param isSentBefore whether the colour from here is in Moon+'s file before the note from the phone is */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aNoteFromThePhoneOutlastsAColourThatWasChosenHereLater(boolean isSentBefore) {
        sent(NAVY, SOON);
        MoonAnnotationRecord onThePhone = at(LATER_ON, in(NAVY).withNoteText("the phone's"));
        changeHere(annotations().getLast().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), TOMORROW);
        if (isSentBefore) {
            syncOne();
        }

        moonHas(TOMORROW.plusSeconds(60), highlight(CITIZEN), onThePhone);
        sync();

        assertThat(annotations().getLast()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("the phone's", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", RED);
    }

    /** What the phone got with the highlight, and changed there, isn't older than a colour that came to it later. */
    @Test
    void aNoteThatThePhoneChangedOutlastsAColourThatWasChosenHereLater() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        changeHere("first", SOON);
        syncOne();
        MoonAnnotationRecord onThePhone = at(LATER_ON, in(NAVY).withNoteText("the phone's"));
        changeHere(only().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), TOMORROW);
        syncOne();

        moonHas(TOMORROW.plusSeconds(60), onThePhone);
        sync();

        assertThat(only()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("the phone's", "#FF0000");
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", RED);
    }

    /** With a blank more, it has another place in Grimmory, but none of its own in Moon+. */
    @Test
    void aPassageThatWasDeletedInMoonIsNotSentAsLongAsItsFirstHighlightIsHere() {
        sent(BLOODY, SOON);
        moonUploads(LATER_ON, notes().records().toArray(MoonAnnotationRecord[]::new));
        sync();
        moonHas(TOMORROW, highlight(CITIZEN));
        sync();
        long first = annotations().getLast().getId();
        String withBlank = shown().substring(shown().indexOf(BLOODY), shown().indexOf(BLOODY) + BLOODY.length() + 1);
        highlightHere(cfiOf(withBlank), withBlank, "#FACC15", null, TOMORROW.plusSeconds(60));

        MoonSyncHistoryEntry entry = syncOne();

        assertThat(entry).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncResult.UNRESOLVABLE, new MoonHighlightChanges(0, 0, 0, 0, 0, 1, List.of(new LeftOut(withBlank, MoonHighlightProblem.AMBIGUOUS))));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
        assertThat(warnings()).isEmpty();

        annotationService.deleteAnnotation(first);
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
    }

    // ---- What else is in Moon+'s file ----

    @Test
    void theRecordOfADeletedNoteMakesRoom() {
        MoonAnnotationRecord elsewhere = deleted(highlight(BLOODY));
        // Moon+ writes the lines of its note as they are, and then takes such a record for a highlight without a length.
        MoonAnnotationRecord ofTwoLines = deleted(highlight(NAVY)).withRawNote("two\nlines");
        MoonAnnotationRecord ghost = moved(highlight(NAVY).withText(""), CHAPTER, 0, highlight(NAVY).offset());
        moonHas(NOW, highlight(CITIZEN));
        String text = notes().toText() + "#\n" + lines(ofTwoLines) + "#\n" + lines(ghost) + "#\n" + lines(elsewhere);
        store.write(NOTES, zipped(text));
        link();
        pull();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, SOON);

        syncOne();

        assertThat(notes().records()).extracting(MoonAnnotationRecord::kind, MoonAnnotationRecord::offset).containsExactly(
                tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, highlight(CITIZEN).offset()), tuple(MoonAnnotationRecord.Kind.DELETED, highlight(BLOODY).offset()),
                tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, highlight(NAVY).offset()));
    }

    /** Moon+ would lose one of the two, or both. */
    @Test
    void aBookmarkAtTheSameCharacterIsAWarningUntilItIsGone() {
        MoonAnnotationRecord bookmark = moved(bookmark("in the way"), CHAPTER, 0, highlight(NAVY).offset());
        moonHas(NOW, bookmark);
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        MoonFile before = notesFile();

        assertThat(syncOne()).satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.UNRESOLVABLE);
            assertThat(entry.highlights().examples()).containsExactly(new LeftOut(NAVY, MoonHighlightProblem.OCCUPIED));
        });
        assertThat(notesFile()).isEqualTo(before);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHT_BLOCKED);
        assertThat(sync()).isEmpty();
        assertThat(warnings()).hasSize(1);

        moonHas(SOON, bookmark("elsewhere"));
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(warnings()).isEmpty();
    }

    @Test
    void anotherHighlightAtTheSameCharacterIsInTheWayToo() {
        String longer = NAVY + ", " + CITIZEN;
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        highlightHere(cfiOf(longer), longer, "#FACC15", null, SOON);

        assertThat(syncOne().highlights().examples()).containsExactly(new LeftOut(longer, MoonHighlightProblem.OCCUPIED));
        assertThat(notes().records()).hasSize(1);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHT_BLOCKED);
    }

    // ---- Without a file ----

    @Test
    void highlightsWaitForMoonsFileWithAWarning() {
        settings.getProgress().setEnabled(true);
        saveSettings();
        moonIsAt(PLACE, 33.8, NOW);
        link();
        pull();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.NO_MOON_FILE, MoonHighlightChanges.waiting(2));
        assertThat(store.find(NOTES)).isEmpty();
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);
        assertThat(sync()).as("it is said once").isEmpty();
        assertThat(warnings()).hasSize(1);

        // The phone makes it. Opening the book's page is enough.
        moonHas(SOON, bookmark("a bookmark"));
        assertThat(pullOne().highlights()).isEqualTo(sent(2, 0));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN);
        assertThat(warnings()).isEmpty();
    }

    /** Moon+ can't import such a file, and it doesn't say how the phone calls the book. */
    @Test
    void aFileWithOnlyDeletedNotesIsAsGoodAsNone() {
        store.write(NOTES, zipped("#\n" + lines(deleted(highlight(NAVY)))));
        link();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        MoonFile before = notesFile();

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.NO_MOON_FILE);
        assertThat(notesFile()).isEqualTo(before);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);
        assertThat(sync()).isEmpty();

        annotationService.deleteAnnotation(only().getId());
        assertThat(sync()).isEmpty();
        assertThat(warnings()).as("nothing waits any more").isEmpty();
    }

    // ---- When ----

    @Test
    void aHighlightIsSentTwoMinutesAfterTheLastChange() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        ScheduledFuture<?> first = mock(ScheduledFuture.class);
        doReturn(first).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        verify(first, never()).cancel(false);
        annotationService.updateAnnotation(id, UpdateAnnotationRequest.builder().note("a note").build());
        verify(first).cancel(false);
        assertThat(notes().highlights()).isEmpty();

        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text, MoonAnnotationRecord::note).containsExactly(tuple(NAVY, "a note"));
    }

    @Test
    void theEndOfASessionBringsItForward() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        planSyncs();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(new ReadingSessionEndedEvent(userId, bookId)));

        runPlanned(MoonReadingListener.AFTER_SESSION);

        assertThat(notes().highlights()).hasSize(1);
    }

    /** That would sync every book again two minutes after each sync. */
    @Test
    void whatComesFromMoonPlansNothing() {
        moonHas(NOW, highlight(NAVY));
        link();
        planSyncs();
        pull();
        moonHas(SOON, at(SOON, highlight(NAVY).withNoteText("new")));
        pull();

        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void whatSomeoneElseHighlightsIsNotSent() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        planSyncs();
        signIn(otherUserId, true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(sync()).isEmpty();
        assertThat(notes().highlights()).isEmpty();
    }

    @Test
    void turningItOnSendsWhatEveryBookHas() {
        settings.getHighlights().setToMoon(false);
        saveSettings();
        moonHas(NOW, highlight(NAVY));
        syncAll();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        syncAll();
        assertThat(notes().records()).hasSize(1);

        settings.getHighlights().setToMoon(true);
        signIn(userId, true);
        controller.saveSettings(settings);
        awaitSyncAll();

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN);
    }

    // ---- How Moon+ counts characters ----

    /** They were counted in the way that was only assumed to be the phone's, and would show that it is. */
    @Test
    void highlightsFromHereDoNotShowInWhichWayMoonCounts() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, SOON);
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, SOON);
        syncOne();
        EpubPackage epub = EpubPackage.read(file);
        String untrimmed = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(CHAPTER).orElseThrow(), epub, new MoonRenderMode(false, false)).rendered(0).text();
        assertThat(untrimmed.lastIndexOf(CITIZEN)).isNotEqualTo(shown().lastIndexOf(CITIZEN));

        moonHas(TOMORROW, in(NAVY), in(BLOODY), at(LATER_ON, moved(highlight(CITIZEN), CHAPTER, 0, untrimmed.lastIndexOf(CITIZEN))));
        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of()));

        assertThat(annotations().getLast().getCfi())
                .isEqualTo(converter.toSelection(CHAPTER, 0, shown().lastIndexOf(CITIZEN), CITIZEN.length()).orElseThrow().cfi());
    }

    // ---- Only this way ----

    @Test
    void withoutTheOtherWayNothingIsMadeOrChangedHere() {
        onlyToMoon();
        moonHas(NOW, highlight(NAVY), highlight(CITIZEN));
        link();
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, NOW);
        long both = highlightHere(cfiOf(CITIZEN), CITIZEN, "#00AAFF", null, YESTERDAY);
        assertThat(controller.getReaderSync(bookId, bookFileId)).isEqualTo(new MoonReaderSync(false, 3, true));
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::synced).containsExactly(true);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights).containsExactly(MoonSyncDirection.TO_MOON, sent(1, 0));

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(BLOODY, CITIZEN);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN, BLOODY);
        changeHere(both, UpdateAnnotationRequest.builder().note("mine").build(), SOON);
        assertThat(syncOne().highlights()).isEqualTo(sent(0, 1));
        assertThat(in(CITIZEN).noteText()).isEqualTo("mine");
    }

    /** Moon+'s change stays there, and comes once it may. */
    @Test
    void withoutTheOtherWayANewerChangeInMoonIsNotWrittenOver() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        onlyToMoon();
        changeHere("mine", SOON);
        moonHas(TOMORROW, at(LATER_ON, highlight(NAVY).withNoteText("the phone's")));

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.MOON_NEWER, new MoonHighlightChanges(0, 0, 0, 1, 0, 0, List.of()));
        changeHere(only().getId(), UpdateAnnotationRequest.builder().color("#FF0000").build(), LATER_ON.plusSeconds(60));
        assertThat(syncOne().highlights()).isEqualTo(sent(0, 1));
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", RED);

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, TOMORROW);
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(in(NAVY).noteText()).isEqualTo("the phone's");
        assertThat(annotations().getFirst().getNote()).isEqualTo("mine");

        bothWaysAgain();
        sync();
        assertThat(annotations().getFirst()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("the phone's", "#FF0000");
        assertThat(in(NAVY).noteText()).isEqualTo("the phone's");
    }

    @Test
    void withoutTheOtherWayAChangeInMoonOutlastsWhatIsSentAboutTheHighlight() {
        moonHas(NOW, highlight(NAVY), highlight(CITIZEN));
        link();
        pull();
        onlyToMoon();
        moonHas(SOON, at(SOON, highlight(NAVY).withNoteText("the phone's")), at(SOON, highlight(CITIZEN).withColor(RED)));
        assertThat(sync()).isEmpty();
        long navy = annotations().getFirst().getId();
        long citizen = annotations().getLast().getId();
        changeHere(navy, UpdateAnnotationRequest.builder().color("#00FF00").build(), LATER_ON);
        changeHere(citizen, UpdateAnnotationRequest.builder().note("mine").build(), LATER_ON);
        assertThat(syncOne().highlights()).isEqualTo(sent(0, 2));

        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, TOMORROW);
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", 0x7700FF00);
        assertThat(in(CITIZEN)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("mine", RED);

        // The phone had the book open, and doesn't know of any of it.
        moonHas(TOMORROW.plusSeconds(60), at(SOON, highlight(NAVY).withNoteText("the phone's")), at(SOON, highlight(CITIZEN).withColor(RED)));
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 2));
        assertThat(in(NAVY)).extracting(MoonAnnotationRecord::noteText, MoonAnnotationRecord::color).containsExactly("the phone's", 0x7700FF00);

        bothWaysAgain();
        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 2, 0, 0, 0, 0, List.of()));
        assertThat(annotations().getFirst()).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("the phone's", "#00FF00");
        assertThat(annotations().get(1)).extracting(AnnotationEntity::getNote, AnnotationEntity::getColor).containsExactly("mine", "#FF0000");
    }

    @Test
    void withoutTheOtherWayTheHistorySaysThatAChangeInMoonWasReplaced() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        onlyToMoon();
        changeHere("mine", LATER_ON);
        moonHas(TOMORROW, at(SOON, highlight(NAVY).withNoteText("the phone's")));

        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(0, 0, 1, 0, 0, 0, List.of()));
        assertThat(in(NAVY).noteText()).isEqualTo("mine");
    }

    @Test
    void nothingIsSentWhileTheSwitchIsOff() {
        settings.getHighlights().setToMoon(false);
        saveSettings();
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        MoonFile before = notesFile();
        planSyncs();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        changeHere("mine", SOON);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(sync()).isEmpty();
        assertThat(notesFile()).isEqualTo(before);
    }

    // ---- What goes wrong ----

    /** Its own highlight has to come first, and mustn't be lost. */
    @Test
    void whenMoonWritesItsFileMeanwhileThatIsLookedAtFirst() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        beforeWriting(1, () -> moonHas(LATER_ON, highlight(NAVY), highlight(BLOODY)));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(1, 0)));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, BLOODY, CITIZEN);
        assertThat(annotations()).hasSize(3);
    }

    @Test
    void aFileThatKeepsChangingIsLeftToTheNextSync() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        AtomicInteger writes = new AtomicInteger();
        beforeWriting(99, () -> moonHas(SOON.plusSeconds(writes.incrementAndGet()), highlight(NAVY)));

        assertThat(sync()).isEmpty();
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);

        factory().store = store;
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
    }

    @Test
    void aFolderThatMayOnlyBeReadIsAWarningUntilItWorks() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        store.readOnly = true;

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.READ_ONLY);
        assertThat(warnings()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem).containsExactly(tuple(MoonWarningKind.HIGHLIGHTS_NOT_SENT, Problem.READ_ONLY));
        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_FAILED.getPath()),
                eq(new MoonSyncFailure("Ulysses", MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.READ_ONLY, "Ulysses.epub")));

        store.readOnly = false;
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(warnings()).isEmpty();
    }

    @Test
    void warningsAboutSendingAreHiddenWhileNothingIsSent() {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        sync();
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);

        settings.getHighlights().setToMoon(false);
        saveSettings();

        assertThat(warnings()).isEmpty();
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldSend() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonHas(NOW, highlight(NAVY), highlight(BLOODY));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#00AAFF", "mine", TOMORROW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        MoonFile before = notesFile();

        List<MoonSyncHistoryEntry> entries = sync();

        assertThat(entries).allMatch(MoonSyncHistoryEntry::dryRun).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 1, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, sent(1, 1)));
        assertThat(notesFile()).isEqualTo(before);
        assertThat(annotations()).hasSize(2);
        assertThat(known()).isEmpty();
        sync();
        assertThat(controller.getBookHistory(bookId, null).entries()).as("it says so once").hasSize(2);

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::highlights).containsExactlyElementsOf(entries.stream().map(MoonSyncHistoryEntry::highlights).toList());
        assertThat(notes().highlights()).hasSize(3);
    }

    @Test
    void aDryRunSaysThatHighlightsWaitButDoesNotWarn() {
        linkWithoutNotes();
        settings.getRunning().setDryRun(true);
        saveSettings();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(MoonSyncResult.NO_MOON_FILE, true);
        assertThat(warnings()).isEmpty();
    }

    /** Moon+ pads tables to the width of its font's text, so nobody knows for certain where a text behind one is. */
    @Test
    void aPlaceThatCanBeOffIsSentAndSaidSo() {
        moonHas(NOW, bookmark("a bookmark"));
        link();
        EpubPackage epub = EpubPackage.read(file);
        MoonChapterAssembly assembly = MoonChapterAssembly.of(epub);
        int number = IntStream.iterate(0, n -> assembly.chapter(n).isPresent(), n -> n + 1).filter(n -> isUncertainAtItsEnd(rendered(epub, assembly, n))).findFirst().orElseThrow();
        MoonRendered rendered = rendered(epub, assembly, number);
        int offset = rendered.exactLength() + 500;
        String text = rendered.text().substring(offset, offset + 60);
        highlightHere(converter.toSelection(number, 0, offset, 60).orElseThrow().cfi(), text, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::note).containsExactly(MoonSyncResult.APPLIED, MoonSyncNote.INEXACT);
    }

    private static MoonRendered rendered(EpubPackage epub, MoonChapterAssembly assembly, int chapter) {
        return MoonChapterText.of(assembly.chapter(chapter).orElseThrow(), epub, MoonRenderMode.DEFAULT).rendered(0);
    }

    private static boolean isUncertainAtItsEnd(MoonRendered text) {
        return text.inexactReason().isPresent() && text.text().length() > text.exactLength() + 1000;
    }

    // ---- Steps ----

    private MoonSyncHistoryEntry syncOne() {
        List<MoonSyncHistoryEntry> entries = sync();
        assertThat(entries).hasSize(1);
        return entries.getFirst();
    }

    private static MoonHighlightChanges sent(int added, int changed) {
        return new MoonHighlightChanges(added, changed, 0, 0, 0, 0, List.of());
    }

    /** Moon+ has another highlight, and got one of Grimmory's, too, but the phone hasn't seen it yet. */
    private void sent(String text, Instant at) {
        moonHas(NOW, highlight(CITIZEN));
        link();
        pull();
        highlightHere(cfiOf(text), text, "#FACC15", null, at);
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
    }

    private void onlyToMoon() {
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
    }

    private void bothWaysAgain() {
        settings.getHighlights().setToGrimmory(true);
        saveSettings();
    }

    private void style(long id, String style) {
        annotationService.updateAnnotation(id, UpdateAnnotationRequest.builder().style(style).build());
    }

    private MoonAnnotationFile notes() {
        return MoonAnnotationFile.parse(store.read(NOTES).orElseThrow());
    }

    private MoonFile notesFile() {
        return store.find(NOTES).orElseThrow();
    }

    /** Moon+'s only highlight of a text. */
    private MoonAnnotationRecord in(String text) {
        List<MoonAnnotationRecord> there = notes().highlights().stream().filter(record -> record.text().equals(text)).toList();
        assertThat(there).as(text).hasSize(1);
        return there.getFirst();
    }

    /** After the phone saw what Grimmory sent. */
    private void moonUploads(Instant at, MoonAnnotationRecord... records) {
        moonHas(at, records);
    }

    /** Moon+ has the book, but no highlight file of it. */
    private void linkWithoutNotes() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
    }

    /** @param times how often, before Grimmory writes to Moon+'s folder */
    private void beforeWriting(int times, Runnable step) {
        MoonStore changing = mock(MoonStore.class, delegatesTo(store));
        AtomicInteger writes = new AtomicInteger();
        doAnswer(call -> {
            if (writes.getAndIncrement() < times) {
                step.run();
            }
            Optional<MoonFile> lastSeen = call.getArgument(2);
            return store.writeIfUnchanged(call.getArgument(0), call.getArgument(1), lastSeen);
        }).when(changing).writeIfUnchanged(any(), any(), any());
        factory().store = changing;
    }

    private static String lines(MoonAnnotationRecord one) {
        return String.join("\n", one.id(), one.filename(), one.path(), one.lowerPath(), "" + one.chapter(), "" + one.split(), "" + one.offset(), "" + one.length(),
                "" + one.color(), "" + one.time(), one.bookmark(), one.note(), one.text(), one.underline(), one.strikethrough(), one.bak()) + "\n";
    }

    private static byte[] zipped(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out)) {
            deflater.write(text.getBytes(UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }
}
