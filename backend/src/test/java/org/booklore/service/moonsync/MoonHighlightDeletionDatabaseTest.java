package org.booklore.service.moonsync;

import org.booklore.exception.APIException;
import org.booklore.model.dto.UpdateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonDeletedHighlights;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonHighlightChanges.LeftOut;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.MoonDeletedHighlightEntity;
import org.booklore.model.enums.MoonHighlightProblem;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonDeletedHighlightRepository;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** A highlight that is deleted on one side goes from the other one, too, and can be brought back for 30 days. */
@DatabaseTest
class MoonHighlightDeletionDatabaseTest extends HighlightSyncDatabaseTest {

    private static final String BLOODY = "the bloody";

    @Autowired
    private MoonDeletedHighlightRepository deletedRepository;
    @Autowired
    private DeletedHighlights deletedHighlights;

    @BeforeEach
    void bothWaysWithDeletions() {
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setDeleteInGrimmory(true);
        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
    }

    // ---- Deleted in Moon+ ----

    @Test
    void aHighlightThatMoonSaysIsDeletedGoesHereToo() {
        synced(highlight(NAVY).withNoteText("a note"), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN), deleted(highlight(NAVY)));

        MoonSyncHistoryEntry entry = syncOne();

        assertThat(only().getText()).isEqualTo(CITIZEN);
        assertThat(entry).extracting(MoonSyncHistoryEntry::kind, MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED, deletions(1));
        assertThat(recentlyDeleted()).singleElement().satisfies(one -> {
            assertThat(one.direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);
            assertThat(one.text()).isEqualTo(NAVY);
            assertThat(one.note()).isEqualTo("a note");
            assertThat(one.color()).isEqualTo("#00AAFF");
            assertThat(one.keptUntil()).isEqualTo(one.deletedAt().plus(Duration.ofDays(30)));
        });
        assertThat(sync()).isEmpty();
    }

    /** Mostly the record is gone by then: Moon+ only keeps it until the book is opened again, or the app is closed. */
    @Test
    void aHighlightThatIsMissingInMoonGoesHereToo() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));

        assertThat(only().getText()).isEqualTo(CITIZEN);
        assertThat(recentlyDeleted()).extracting(MoonDeletedHighlights.Highlight::text).containsExactly(NAVY);
        assertThat(known()).hasSize(1);
    }

    /** Moon+ writes no header then, only what was deleted. */
    @Test
    void theLastHighlightGoesHereToo() {
        synced(highlight(NAVY));
        moonHasOnlyDeleted(SOON, highlight(NAVY));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));

        assertThat(annotations()).isEmpty();
        assertThat(warnings()).isEmpty();
    }

    /** The bookmark shows that the file has all of the phone's notes. */
    @Test
    void theOnlyHighlightNextToABookmarkGoesHereToo() {
        synced(highlight(NAVY), bookmark("a bookmark"));
        moonHas(SOON, bookmark("a bookmark"));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));
        assertThat(annotations()).isEmpty();
    }

    /** As when someone missed the end of the sentence. */
    @Test
    void theOnlyHighlightGoesWhenAnotherOneTakesItsPlace() {
        synced(highlight(NAVY));
        moonHas(SOON, highlight(CITIZEN));

        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 1, 0, 0, 0, List.of()));
        assertThat(only().getText()).isEqualTo(CITIZEN);
    }

    @Test
    void severalAtOnceGoTogether() {
        synced(highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        moonHas(SOON, highlight(BLOODY));

        assertThat(syncOne().highlights()).isEqualTo(deletions(2));
        assertThat(only().getText()).isEqualTo(BLOODY);
        assertThat(recentlyDeleted()).hasSize(2);
    }

    /** As after Moon+ was installed again, when it couldn't get its highlights from Drive before someone made a new one. */
    @Test
    void whatAPhoneLostIsNotDeletedButSentAgain() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(BLOODY));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of())),
                        tuple(MoonSyncDirection.TO_MOON, new MoonHighlightChanges(2, 0, 0, 0, 0, 0, 0, List.of())));

        assertThat(annotations()).hasSize(3);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(BLOODY, NAVY, CITIZEN);
        assertThat(recentlyDeleted()).isEmpty();
    }

    @Test
    void whatAPhoneLostStaysAlsoWhenItCannotBeSentAgain() {
        settings.getHighlights().setToMoon(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(BLOODY));
        pull();
        assertThat(annotations()).hasSize(3);

        // Now the file has what was there before, but still says nothing about the two.
        moonHas(LATER_ON, highlight(BLOODY), highlight("says Joe"));
        pull();
        assertThat(annotations()).hasSize(4);
    }

    /** By then, its file has highlights that were there before, too: those made after it lost the others. */
    @Test
    void whatAPhoneLostIsNotDeletedWhenTheSwitchIsTurnedOnLaterEither() {
        settings.getHighlights().setToMoon(false);
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(BLOODY));
        pull();

        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        pull();
        moonHas(LATER_ON, highlight(BLOODY), highlight("says Joe"));
        pull();

        assertThat(annotations()).hasSize(4);
        assertThat(recentlyDeleted()).isEmpty();
    }

    /** Only what is made here went to Moon+ until then. */
    @Test
    void whatAPhoneLostWhileNothingCameFromItIsNotDeletedLaterEither() {
        synced(highlight(NAVY), highlight(CITIZEN));
        settings.getHighlights().setToGrimmory(false);
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        moonHas(SOON, highlight(BLOODY));
        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(2, 0, 0, 0, 0, 0, 0, List.of()));
        highlightHere(cfiOf("says Joe"), "says Joe", "#FACC15", null, SOON);
        sync();

        settings.getHighlights().setToGrimmory(true);
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        sync();

        assertThat(annotations()).hasSize(4);
        assertThat(notes().highlights()).hasSize(4);
        assertThat(recentlyDeleted()).isEmpty();
    }

    /** Moon+ then deletes the new one itself when the book is opened, by its own record of the old one. */
    @Test
    void aHighlightThatWasDeletedAndMadeAgainOnThePhoneStaysHereWhenMoonLosesIt() {
        settings.getHighlights().setToMoon(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        String longer = NAVY + ", " + CITIZEN;
        moonHas(SOON, at(SOON, highlight(NAVY)), highlight(CITIZEN), deleted(highlight(NAVY)));
        pull();
        moonHas(LATER_ON, highlight(CITIZEN), highlight(BLOODY));
        pull();
        assertThat(annotations()).hasSize(3);

        moonHas(TOMORROW, highlight(CITIZEN), highlight(BLOODY), at(TOMORROW, highlight(longer)), deleted(highlight(NAVY)));
        pull();
        moonHas(TOMORROW.plusSeconds(60), highlight(CITIZEN), highlight(BLOODY));
        pull();

        assertThat(annotations()).extracting(AnnotationEntity::getText).contains(CITIZEN, BLOODY, longer);
    }

    /** The phone's time of the highlight is before the sync that brought it here, and so is that of Moon+'s record when it is deleted. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {NAVY + "|" + BLUE, NAVY + ", " + CITIZEN + "|" + BLUE, NAVY + "|" + RED})
    void aHighlightThatWasMadeAgainOnThePhoneCanBeDeletedThere(String text, int color) {
        MoonAnnotationRecord again = highlight(text).withLook(color, "0", "0", "0");
        syncedMadeAgain(again);

        moonHas(TOMORROW, highlight(BLOODY), deleted(at(SOON, again)));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(BLOODY);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(BLOODY);
        assertThat(sync()).isEmpty();
    }

    /** Also once Moon+ has forgotten that it was deleted. */
    @Test
    void aHighlightThatWasMadeAgainOnThePhoneAndDeletedDoesNotComeBackThereWhileNothingIsDeletedHere() {
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        syncedMadeAgain(highlight(NAVY));

        moonHas(TOMORROW, highlight(BLOODY), deleted(at(SOON, highlight(NAVY))));
        assertThat(sync()).isEmpty();
        moonHas(TOMORROW.plusSeconds(60), highlight(BLOODY), highlight(CITIZEN));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, BLOODY, CITIZEN);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(BLOODY, CITIZEN);
    }

    /** As long as the book stays open, Moon+ uploads its record of the first one again. That has the very time of the highlight made here. */
    @Test
    void aHighlightFromHereThatWasMadeAgainOnThePhoneIsSentAgainWhenMoonLosesIt() {
        syncedMadeAgain(at(SOON, highlight(NAVY)), NOW);

        moonHas(LATER_ON, highlight(BLOODY).withNoteText("a note"), deleted(highlight(NAVY)));
        sync();
        assertThat(in(NAVY).time()).as("later than Moon+'s record").isGreaterThan(NOW.toEpochMilli());
        assertThat(sync()).isEmpty();
        moonHas(TOMORROW, highlight(BLOODY), deleted(highlight(NAVY)));
        sync();
        assertThat(annotations()).hasSize(2);

        moonHas(TOMORROW.plusSeconds(60), highlight(BLOODY).withNoteText("another"), deleted(in(NAVY)));
        sync();
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(BLOODY);
    }

    /** Google can't be reached to send it, and the next sync sees the same file. */
    @Test
    void aHighlightThatWasMadeAgainOnThePhoneStaysHereWhenItCantBeSentAgain() {
        syncedMadeAgain(at(SOON, highlight(NAVY)), NOW);
        settings.getHighlights().setToMoon(false);
        saveSettings();
        moonHas(LATER_ON, highlight(BLOODY).withNoteText("a note"), deleted(highlight(NAVY)));
        sync();
        settings.getHighlights().setToMoon(true);
        saveSettings();
        sync();

        assertThat(annotations()).hasSize(2);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, BLOODY);
    }

    /**
     * The first deletion wasn't uploaded, and Moon+ brought the highlight back from its old file, with its time. It still has the record of the deletion, until the
     * book is opened again.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aHighlightThatMoonBroughtBackAfterItsDeletionCanStillBeDeletedThere(boolean isOpenedAgain) {
        synced(highlight(NAVY), highlight(BLOODY));
        moonHas(SOON, highlight(NAVY), highlight(BLOODY).withNoteText("a note"), deleted(highlight(NAVY)));
        MoonFile before = notesFile();
        sync();
        assertThat(annotations()).hasSize(2);
        assertThat(notesFile()).as("with the record, by which the phone deletes it").isEqualTo(before);

        if (isOpenedAgain) {
            moonHas(LATER_ON, highlight(BLOODY).withNoteText("another"));
        } else {
            moonHas(LATER_ON, highlight(BLOODY).withNoteText("a note"), deleted(highlight(NAVY)));
        }
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(BLOODY);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(BLOODY);
        assertThat(sync()).isEmpty();
    }

    // ---- What Moon+ loses by itself ----

    /** Moon+ deletes both when the book is opened again, and writes no record of either. */
    @Test
    void aHighlightThatMoonLosesToABookmarkAtTheSamePlaceIsSentAgain() {
        synced(highlight(NAVY), highlight(BLOODY), moved(bookmark("at the same place"), CHAPTER, 0, highlight(NAVY).offset()));

        moonHas(SOON, highlight(BLOODY).withNoteText("a note"));
        sync();

        assertThat(annotations()).hasSize(2);
        in(NAVY);
        assertThat(recentlyDeleted()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    @Test
    void twoHighlightsThatMoonLosesToEachOtherStayHere() {
        synced(highlight(NAVY), highlight(NAVY + ", " + CITIZEN), highlight(BLOODY));

        moonHas(SOON, highlight(BLOODY).withNoteText("a note"));
        sync();

        assertThat(annotations()).hasSize(3);
        assertThat(recentlyDeleted()).isEmpty();
    }

    @Test
    void aHighlightNextToABookmarkIsDeletedHereWhenSomeoneDeletesItOnThePhone() {
        MoonAnnotationRecord bookmark = moved(bookmark("at the same place"), CHAPTER, 0, highlight(NAVY).offset());
        synced(highlight(NAVY), highlight(BLOODY), bookmark);

        moonHas(SOON, highlight(BLOODY), bookmark, deleted(highlight(NAVY)));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(BLOODY);
    }

    /** By that, Moon+ only deletes bookmarks. */
    @Test
    void theRecordOfADeletedBookmarkIsNotOneOfAHighlight() {
        MoonAnnotationRecord bookmark = at(SOON, moved(bookmark("in the way"), CHAPTER, 0, highlight(NAVY).offset()));
        synced(highlight(CITIZEN), highlight(BLOODY), bookmark);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        sync();
        MoonAnnotationRecord record = deleted(bookmark);
        moonHas(LATER_ON, highlight(CITIZEN), highlight(BLOODY), record);
        sync();
        in(NAVY);

        // The book was still open, and Moon+ hasn't seen the highlight.
        moonHas(TOMORROW, highlight(CITIZEN), highlight(BLOODY).withNoteText("a note"), record);
        sync();

        assertThat(annotations()).hasSize(3);
        in(NAVY);
    }

    /** When it loads them, it keeps the last one of the same text and colour within a few words. */
    @Test
    void aHighlightThatMoonMergesWithAnotherOneIsNotDeletedHere() {
        MoonAnnotationRecord first = highlight(CITIZEN);
        MoonAnnotationRecord second = moved(first, CHAPTER, 0, first.offset() + 30);
        synced(first, highlight(BLOODY));

        moonHas(SOON, second, highlight(BLOODY));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).contains(CITIZEN, BLOODY);
        assertThat(recentlyDeleted()).isEmpty();
    }

    /** One was deleted here, but stays in Moon+: so the phone had two. */
    @Test
    void whatAPhoneLostIsNotDeletedHereWhenAnotherOneWasDeletedHereBefore() {
        settings.getHighlights().setDeleteInMoon(false);
        saveSettings();
        synced(highlight(NAVY), highlight(BLOODY));
        deleteHere(BLOODY);
        sync();

        moonHas(SOON, highlight(CITIZEN));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN);
    }

    @Test
    void twoHighlightsAtTheSamePlaceThatWereBothDeletedHereGoFromThePhone() {
        String longer = NAVY + ", " + CITIZEN;
        synced(highlight(NAVY), highlight(longer), highlight(BLOODY));
        deleteHere(NAVY);
        deleteHere(longer);

        assertThat(syncOne().highlights()).isEqualTo(deletions(2));

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(BLOODY);
        assertThat(notes().records()).filteredOn(MoonAnnotationRecord::isDeleted).hasSize(1);
        assertThat(sync()).isEmpty();
    }

    /** Two highlights, of which the first was deleted on the phone and made again at the same place. */
    private void syncedMadeAgain(MoonAnnotationRecord again) {
        syncedMadeAgain(again, SOON.plusSeconds(60));
    }

    /** @param changedHere what Grimmory says of when they were changed last */
    private void syncedMadeAgain(MoonAnnotationRecord again, Instant changedHere) {
        synced(highlight(NAVY), highlight(BLOODY));
        moonHas(SOON, at(SOON, again), highlight(BLOODY), deleted(highlight(NAVY)));
        sync();
        annotations().forEach(one -> updatedAt(one.getId(), changedHere));
        assertThat(sync()).isEmpty();
        assertThat(annotations()).hasSize(2);
    }

    /** Someone tried it out after Moon+ was installed again. */
    @Test
    void whatAPhoneLostIsNotDeletedByTheRecordOfAnotherNote() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHasOnlyDeleted(SOON, highlight(BLOODY));

        sync();

        assertThat(annotations()).hasSize(2);
        assertThat(recentlyDeleted()).isEmpty();
    }

    /** They were deleted one after the other, and only the record of the last one is left. */
    @Test
    void allHighlightsGoWithTheLastOne() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHasOnlyDeleted(SOON, highlight(CITIZEN));

        assertThat(syncOne().highlights()).isEqualTo(deletions(2));
        assertThat(annotations()).isEmpty();
    }

    /** Moon+ adds its list of deleted notes to the file of any book, and a passage can be highlighted anew right after that. */
    @Test
    void aRecordOfADeletedNoteDoesNothingToOthers() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, at(SOON, highlight(NAVY)), highlight(CITIZEN), deleted(highlight(NAVY)), deleted(highlight(BLOODY)));

        assertThat(sync()).isEmpty();
        assertThat(annotations()).hasSize(2);
        assertThat(notes().records()).as("without the one that would delete the live highlight on the phone").extracting(MoonAnnotationRecord::kind, MoonAnnotationRecord::offset)
                .containsExactly(tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, highlight(NAVY).offset()), tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, highlight(CITIZEN).offset()),
                        tuple(MoonAnnotationRecord.Kind.DELETED, highlight(BLOODY).offset()));
        assertThat(sync()).isEmpty();
    }

    /** The phone had the book open, and uploads its own without it. */
    @Test
    void aHighlightThatThePhoneNeverHadIsNotTakenForADeletedOne() {
        synced(highlight(CITIZEN));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        moonHas(SOON, highlight(CITIZEN), highlight(BLOODY));

        sync();

        assertThat(annotations()).hasSize(3);
        assertThat(in(NAVY).noteText()).isEmpty();
    }

    /** Then only the record can tell. */
    @Test
    void aHighlightFromHereThatIsDeletedOnThePhoneRightAwayGoesHereToo() {
        synced(highlight(CITIZEN));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "one\ntwo\nthree", NOW);
        syncOne();
        MoonAnnotationRecord record = deleted(in(NAVY)).withRawNote("one\ntwo\nthree");
        moonHas(SOON, highlight(CITIZEN));
        store.write(NOTES, zipped(notes().toText() + "#\n" + lines(record)));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));
        assertThat(only().getText()).isEqualTo(CITIZEN);
    }

    /** Grimmory wrote the file, but doesn't know that. The phone had the book open, and never got the highlight. */
    @Test
    void whenGooglesAnswerIsLostTheHighlightIsNotTakenForADeletedOne() {
        synced(highlight(CITIZEN), highlight("says Joe"));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        withLostAnswer(this::sync);
        assertThat(in(NAVY)).isNotNull();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.FAILED);

        moonHas(SOON, highlight(CITIZEN), highlight("says Joe"), highlight(BLOODY));
        sync();

        assertThat(annotations()).hasSize(4);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).contains(NAVY);
    }

    /** The file is still the one whose answer was lost. */
    @Test
    void whenTheNextWriteFailsTooTheHighlightIsNotTakenForADeletedOne() {
        synced(highlight(CITIZEN), highlight("says Joe"));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        withLostAnswer(this::sync);
        sync();
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, NOW);
        store.readOnly = true;
        sync();
        store.readOnly = false;
        sync();

        moonHas(SOON, highlight(CITIZEN), highlight("says Joe"), highlight("your glorious"));
        sync();

        assertThat(annotations()).hasSize(5);
        assertThat(recentlyDeleted()).isEmpty();
    }

    @Test
    void whenGooglesAnswerIsLostADeletedHighlightIsStillDeletedAndListed() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        withLostAnswer(this::sync);
        sync();
        assertThat(recentlyDeleted()).hasSize(1);

        moonHas(SOON, highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, BLOODY);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY);
    }

    /** As with two changes: the newer one counts. Nobody knows when it was deleted, only that it was before the phone wrote the file. */
    @Test
    void aHighlightThatWasChangedHereLaterStaysAndGoesBackToMoon() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        changeHere("mine", LATER_ON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));
        assertThat(in(NAVY).noteText()).isEqualTo("mine");
        assertThat(annotations()).hasSize(2);
    }

    @Test
    void aHighlightThatWasChangedHereBeforeGoes() {
        synced(highlight(NAVY), highlight(CITIZEN));
        changeHere("mine", SOON);
        moonHas(LATER_ON, highlight(CITIZEN));

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));
        assertThat(recentlyDeleted()).extracting(MoonDeletedHighlights.Highlight::note).containsExactly("mine");
    }

    @Test
    void withoutTheSwitchItStaysUntilThatIsTurnedOn() {
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN), deleted(highlight(NAVY)));
        assertThat(sync()).isEmpty();
        assertThat(annotations()).hasSize(2);

        settings.getHighlights().setDeleteInGrimmory(true);
        signIn(userId, true);
        controller.saveSettings(settings, false);
        awaitSyncAll();
        signIn(userId, false);

        assertThat(only().getText()).isEqualTo(CITIZEN);
        assertThat(recentlyDeleted()).hasSize(1);
    }

    /** With changes from Moon+ off, nothing here follows Moon+. */
    @Test
    void withoutChangesFromMoonNothingIsDeletedHereEither() {
        synced(highlight(NAVY), highlight(CITIZEN));
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        moonHas(SOON, highlight(CITIZEN), deleted(highlight(NAVY)));

        assertThat(sync()).isEmpty();
        assertThat(annotations()).hasSize(2);
    }

    // ---- Deleted here ----

    @Test
    void aHighlightThatIsDeletedHereGoesFromMoonToo() {
        synced(highlight(NAVY).withNoteText("a note"), highlight(CITIZEN), bookmark("a bookmark"));
        planSyncs();
        deleteHere(NAVY);
        assertThat(recentlyDeleted()).as("it isn't deleted in Moon+ yet").isEmpty();

        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(notes().records()).extracting(MoonAnnotationRecord::kind, MoonAnnotationRecord::offset).containsExactly(
                tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, highlight(CITIZEN).offset()), tuple(MoonAnnotationRecord.Kind.BOOKMARK, 0L),
                tuple(MoonAnnotationRecord.Kind.DELETED, highlight(NAVY).offset()));
        assertThat(controller.getBookHistory(bookId, null).entries()).first()
                .extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, deletions(1));
        assertThat(recentlyDeleted()).extracting(MoonDeletedHighlights.Highlight::direction, MoonDeletedHighlights.Highlight::text, MoonDeletedHighlights.Highlight::note)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, NAVY, "a note"));
        assertThat(sync()).isEmpty();
        assertThat(annotations()).hasSize(1);
    }

    /** It had the book open, and doesn't know yet. */
    @Test
    void anOldCopyThatThePhoneUploadsAgainIsDeletedAgain() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        syncOne();
        Instant first = recentlyDeleted().getFirst().deletedAt();
        moonHas(SOON, highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of())), tuple(MoonSyncDirection.TO_MOON, deletions(1)));

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, BLOODY);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY);
        assertThat(recentlyDeleted()).singleElement().satisfies(one -> assertThat(one.deletedAt()).isEqualTo(first));
    }

    @Test
    void onceThePhoneHasDeletedItNothingIsAwaitedAnyMore() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        syncOne();
        assertThat(deletedRepository.findAll()).singleElement().matches(MoonDeletedHighlightEntity::isAwaitsPhone);
        moonHas(SOON, highlight(CITIZEN), highlight(BLOODY));
        sync();

        assertThat(deletedRepository.findAll()).singleElement().matches(one -> !one.isAwaitsPhone());
        assertThat(recentlyDeleted()).hasSize(1);

        moonHas(LATER_ON, highlight(CITIZEN), highlight(BLOODY), at(LATER_ON, highlight(NAVY)));
        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));
        assertThat(recentlyDeleted()).as("both sides have it again").isEmpty();
    }

    @Test
    void aChangeOnThePhoneAfterThatBringsItBack() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        moonHas(LATER_ON, at(SOON, highlight(NAVY).withNoteText("the phone's")), highlight(CITIZEN));

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_GRIMMORY, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));

        assertThat(annotations()).extracting(AnnotationEntity::getText, AnnotationEntity::getNote).containsExactly(tuple(CITIZEN, null), tuple(NAVY, "the phone's"));
        assertThat(in(NAVY).noteText()).isEqualTo("the phone's");
        assertThat(deletedRepository.findAll()).isEmpty();
    }

    /** The file keeps its header, so Moon+ can read it, and what the phone calls the book, so more can be added. */
    @Test
    void afterTheLastOneMoonsFileCanStillBeUsed() {
        synced(highlight(NAVY));
        deleteHere(NAVY);
        syncOne();
        assertThat(notes().header()).isPresent();
        assertThat(notes().records()).singleElement().matches(MoonAnnotationRecord::isDeleted);

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);

        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));
        assertThat(in(CITIZEN)).extracting(MoonAnnotationRecord::filename, MoonAnnotationRecord::path).containsExactly("Ulysses", highlight(NAVY).path());
        assertThat(warnings()).isEmpty();
    }

    /** As a highlight that is deleted in Moon+ stays here without the other switch. */
    @Test
    void withoutTheSwitchItStaysInMoonAndDoesNotComeBack() {
        settings.getHighlights().setDeleteInMoon(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        MoonFile before = notesFile();
        assertThat(sync()).isEmpty();
        assertThat(notesFile()).isEqualTo(before);

        moonHas(SOON, highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        assertThat(syncOne().highlights()).isEqualTo(new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of()));
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, BLOODY);
        assertThat(notes().highlights()).hasSize(3);
        assertThat(recentlyDeleted()).isEmpty();

        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights).containsExactly(MoonSyncDirection.TO_MOON, deletions(1));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, BLOODY);
    }

    /** With a blank more, so that it is another place here, but the same in Moon+. */
    @Test
    void oneThatIsMadeAnewHereReplacesTheOldOneInMoon() {
        synced(highlight(BLOODY).withNoteText("old"), highlight(CITIZEN));
        deleteHere(BLOODY);
        String withBlank = shown().substring(shown().indexOf(BLOODY), shown().indexOf(BLOODY) + BLOODY.length() + 1);
        highlightHere(cfiOf(withBlank), withBlank, "#FACC15", null, SOON);

        sync();

        assertThat(in(BLOODY)).extracting(MoonAnnotationRecord::color, MoonAnnotationRecord::noteText).containsExactly(0x77FACC15, "");
        assertThat(notes().records()).hasSize(2);
        assertThat(annotations()).hasSize(2).allMatch(one -> one.getNote() == null);
        assertThat(deletedRepository.findAll()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    /** Moon+ would delete the bookmark, too: it only goes by where a note starts. */
    @Test
    void aHighlightThatSharesItsPlaceWithABookmarkStaysInMoonWithAWarning() {
        MoonAnnotationRecord bookmark = moved(bookmark("at the same place"), CHAPTER, 0, highlight(NAVY).offset());
        synced(highlight(NAVY), highlight(CITIZEN), bookmark);
        deleteHere(NAVY);
        MoonFile before = notesFile();

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, entry -> entry.highlights().examples())
                .containsExactly(MoonSyncResult.UNRESOLVABLE, List.of(new LeftOut(NAVY, MoonHighlightProblem.OCCUPIED)));

        assertThat(notesFile()).isEqualTo(before);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHT_BLOCKED);
        assertThat(sync()).isEmpty();
    }

    @Test
    void oneThatWasDeletedOnBothSidesIsNothingToBringBack() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        moonHas(SOON, highlight(CITIZEN));

        assertThat(sync()).isEmpty();
        assertThat(deletedRepository.findAll()).isEmpty();
    }

    /** Grimmory wrote the file in between, but not about this one. */
    @Test
    void oneThatWasDeletedOnThePhoneBeforeThatSwitchWasOnIsNothingToBringBackEither() {
        settings.getHighlights().setDeleteInGrimmory(false);
        saveSettings();
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        sync();
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, SOON);
        sync();
        deleteHere(NAVY);
        sync();

        assertThat(recentlyDeleted()).isEmpty();
        assertThat(deletedRepository.findAll()).isEmpty();
    }

    /** Nothing was known of it when it was deleted, but Moon+ has it by then. */
    @Test
    void aHighlightThatIsDeletedWhileItIsSentGoesFromMoonWithTheNextSync() {
        synced(highlight(CITIZEN));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        MoonStore slow = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            deleteHere(NAVY);
            Optional<MoonFile> lastSeen = call.getArgument(2);
            return store.writeIfUnchanged(call.getArgument(0), call.getArgument(1), lastSeen);
        }).when(slow).writeIfUnchanged(any(), any(), any());
        factory().store = slow;
        sync();
        factory().store = store;
        assertThat(in(NAVY)).isNotNull();

        assertThat(syncOne().highlights()).isEqualTo(deletions(1));

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
        assertThat(only().getText()).isEqualTo(CITIZEN);
    }

    /** They were counted in the way that was only assumed to be the phone's, and are still in its file. */
    @Test
    void highlightsFromHereDoNotShowInWhichWayMoonCountsAfterTheyWereDeletedEither() {
        settings.getHighlights().setDeleteInMoon(false);
        saveSettings();
        synced(bookmark("a bookmark"));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, NOW);
        syncOne();
        deleteHere(NAVY);
        deleteHere(BLOODY);
        EpubPackage epub = EpubPackage.read(file);
        String untrimmed = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(CHAPTER).orElseThrow(), epub, new MoonRenderMode(false, false)).rendered(0).text();

        moonHas(TOMORROW, in(NAVY), in(BLOODY), at(LATER_ON, moved(highlight(CITIZEN), CHAPTER, 0, untrimmed.lastIndexOf(CITIZEN))));
        sync();

        assertThat(only().getCfi()).isEqualTo(converter.toSelection(CHAPTER, 0, shown().lastIndexOf(CITIZEN), CITIZEN.length()).orElseThrow().cfi());
    }

    @Test
    void whatSomeoneElseDeletesIsNotMoons() {
        synced(highlight(NAVY));
        signIn(otherUserId, true);
        long theirs = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        annotationService.deleteAnnotation(theirs);
        signIn(userId, false);

        assertThat(deletedRepository.findAll()).isEmpty();
        assertThat(sync()).isEmpty();
        assertThat(notes().highlights()).hasSize(1);
    }

    // ---- Back again ----

    @Test
    void oneThatWasDeletedInMoonComesBackOnBothSides() {
        synced(highlight(NAVY).withNoteText("a note"), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN), deleted(highlight(NAVY)));
        sync();
        Long before = recentlyDeleted().getFirst().id();

        assertThat(controller.restoreHighlight(bookId, before)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, new MoonHighlightChanges(1, 0, 0, 0, 0, 0, 0, List.of())));

        assertThat(annotations()).extracting(AnnotationEntity::getText, AnnotationEntity::getCfi, AnnotationEntity::getNote, AnnotationEntity::getColor, AnnotationEntity::getStyle)
                .contains(tuple(NAVY, cfiOf(NAVY), "a note", "#00AAFF", "highlight"));
        assertThat(annotations().getLast().getChapterTitle()).isEqualTo(converter.chapterTitle(CHAPTER).orElseThrow());
        assertThat(notes().records()).as("the record of the deleted one would delete it again").extracting(MoonAnnotationRecord::kind, MoonAnnotationRecord::text)
                .containsExactly(tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, CITIZEN), tuple(MoonAnnotationRecord.Kind.HIGHLIGHT, NAVY));
        assertThat(in(NAVY).noteText()).isEqualTo("a note");
        assertThat(recentlyDeleted()).isEmpty();
        assertThat(sync()).isEmpty();

        // The phone had the book open all the time: it doesn't have the new one, but still what it says of the old one.
        moonHas(LATER_ON, highlight(CITIZEN), highlight(BLOODY), deleted(highlight(NAVY)));
        sync();
        assertThat(annotations()).hasSize(3);
        assertThat(notes().records()).noneMatch(MoonAnnotationRecord::isDeleted).hasSize(3);
    }

    @Test
    void oneThatWasDeletedHereComesBackOnBothSides() {
        synced(highlight(NAVY), highlight(CITIZEN));
        deleteHere(NAVY);
        syncOne();

        controller.restoreHighlight(bookId, recentlyDeleted().getFirst().id());

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, NAVY);
        assertThat(notes().records()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, NAVY);
        // The phone never knew of any of it.
        moonHas(SOON, highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        sync();
        assertThat(annotations()).hasSize(3);
        assertThat(notes().highlights()).hasSize(3);
    }

    @Test
    void afterThirtyDaysItIsGone() {
        synced(highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        moonHas(SOON, highlight(CITIZEN), highlight(BLOODY));
        deleteHere(BLOODY);
        sync();
        assertThat(recentlyDeleted()).hasSize(2);
        long id = recentlyDeleted().getFirst().id();
        syncedAt(Instant.now().minus(Duration.ofDays(30)).plusSeconds(60));
        assertThat(recentlyDeleted()).hasSize(2);

        syncedAt(Instant.now().minus(Duration.ofDays(30)).minusSeconds(60));

        assertThat(recentlyDeleted()).isEmpty();
        assertThatThrownBy(() -> controller.restoreHighlight(bookId, id)).isInstanceOfSatisfying(APIException.class,
                failure -> assertThat(failure.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        deletedHighlights.prune();
        assertThat(deletedRepository.findAll()).as("the phone may still have the other one").extracting(MoonDeletedHighlightEntity::getText).containsExactly(BLOODY);
    }

    /** There can only be one at a place. */
    @Test
    void whereOneWasMadeAnewNoneComesBack() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        sync();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, SOON);

        assertThatThrownBy(() -> controller.restoreHighlight(bookId, recentlyDeleted().getFirst().id())).isInstanceOfSatisfying(APIException.class,
                failure -> assertThat(failure.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(recentlyDeleted()).hasSize(1);

        sync();
        assertThat(recentlyDeleted()).as("both sides have the new one").isEmpty();
    }

    @Test
    void itCanBeBroughtBackAfterTheBookWasLinkedAnew() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        sync();
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("DELETE FROM MoonBookMatchEntity").executeUpdate());
        link();

        controller.restoreHighlight(bookId, recentlyDeleted().getFirst().id());

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, NAVY);
        assertThat(annotations()).hasSize(2);
    }

    @Test
    void onlyTheLinkedUserAndAdminsSeeThem() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        sync();
        long id = recentlyDeleted().getFirst().id();

        signIn(otherUserId, false);
        assertThat(controller.getDeletedHighlights(bookId)).isEqualTo(MoonDeletedHighlights.NONE);
        assertThatThrownBy(() -> controller.restoreHighlight(bookId, id)).isInstanceOf(APIException.class);

        signIn(otherUserId, true);
        assertThat(recentlyDeleted()).hasSize(1);
        controller.restoreHighlight(bookId, id);
        assertThat(annotations()).as("it is the linked user's").hasSize(2);
    }

    // ---- History ----

    @Test
    void whatASyncDidBeforeItCouldDeleteIsStillShown() {
        synced(highlight(NAVY));
        transactionTemplate.executeWithoutResult(_ -> em.createNativeQuery("""
                UPDATE moon_sync_history SET highlights = '{"added":3,"changed":2,"replaced":0,"kept":1,"paired":0,"leftOut":0,"examples":[]}'
                """).executeUpdate());

        assertThat(controller.getBookHistory(bookId, null).entries()).extracting(MoonSyncHistoryEntry::highlights)
                .containsExactly(new MoonHighlightChanges(3, 2, 0, 0, 1, 0, 0, List.of()));
    }

    // ---- Dry run ----

    @Test
    void aDryRunOnlySaysWhatItWouldDelete() {
        synced(highlight(NAVY), highlight(CITIZEN), highlight(BLOODY));
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonHas(SOON, highlight(CITIZEN), highlight(BLOODY));
        deleteHere(BLOODY);
        MoonFile before = notesFile();

        List<MoonSyncHistoryEntry> entries = sync();

        assertThat(entries).allMatch(MoonSyncHistoryEntry::dryRun).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::highlights)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, deletions(1)), tuple(MoonSyncDirection.TO_MOON, deletions(1)));
        assertThat(annotations()).hasSize(2);
        assertThat(notesFile()).isEqualTo(before);
        assertThat(recentlyDeleted()).isEmpty();

        settings.getRunning().setDryRun(false);
        saveSettings();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::highlights).containsExactly(deletions(1), deletions(1));
        assertThat(only().getText()).isEqualTo(CITIZEN);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
    }

    @Test
    void nothingIsBroughtBackInADryRun() {
        synced(highlight(NAVY), highlight(CITIZEN));
        moonHas(SOON, highlight(CITIZEN));
        sync();
        assertThat(controller.getDeletedHighlights(bookId).restorable()).isTrue();
        settings.getRunning().setDryRun(true);
        saveSettings();

        assertThat(controller.getDeletedHighlights(bookId).restorable()).isFalse();
        assertThatThrownBy(() -> controller.restoreHighlight(bookId, recentlyDeleted().getFirst().id())).isInstanceOfSatisfying(APIException.class,
                failure -> assertThat(failure.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(annotations()).hasSize(1);
        assertThat(recentlyDeleted()).hasSize(1);
    }

    // ---- Steps ----

    private static MoonHighlightChanges deletions(int count) {
        return new MoonHighlightChanges(0, 0, 0, count, 0, 0, 0, List.of());
    }

    /** Moon+ has these, and Grimmory, too. */
    private void synced(MoonAnnotationRecord... records) {
        moonHas(NOW, records);
        link();
        sync();
        annotations().forEach(one -> updatedAt(one.getId(), NOW));
        assertThat(sync()).isEmpty();
    }

    /** Google writes the file, and then the connection breaks. */
    private void withLostAnswer(Runnable step) {
        MoonStore broken = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            Optional<MoonFile> lastSeen = call.getArgument(2);
            store.writeIfUnchanged(call.getArgument(0), call.getArgument(1), lastSeen);
            throw new MoonStoreException(Problem.UNREACHABLE, "no answer");
        }).when(broken).writeIfUnchanged(any(), any(), any());
        factory().store = broken;
        step.run();
        factory().store = store;
    }

    /** Right after {@link #NOW}, however long the other tests took. */
    private void deleteHere(String text) {
        annotationService.deleteAnnotation(annotations().stream().filter(one -> one.getText().equals(text)).findFirst().orElseThrow().getId());
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonDeletedHighlightEntity h SET h.deletedAt = :at WHERE h.deletedAt > :at")
                .setParameter("at", NOW.plusSeconds(1)).executeUpdate());
    }

    private List<MoonDeletedHighlights.Highlight> recentlyDeleted() {
        return controller.getDeletedHighlights(bookId).highlights();
    }

    private void syncedAt(Instant at) {
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonDeletedHighlightEntity h SET h.syncedAt = :at").setParameter("at", at).executeUpdate());
    }
}
