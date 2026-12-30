package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Grimmory makes Moon+'s highlight file for a book that has none, from a spare file. */
@DatabaseTest
class MoonHighlightFileDatabaseTest extends HighlightSyncDatabaseTest {

    /** The name of a download from Grimmory's catalog. The book has no author. */
    private static final String STARTED = "Ulysses -.epub";
    private static final String MOON = "OPDS/Stanza iPhone/Aldiko/Moon+ Reader(Android)";

    @Autowired
    private MoonBookMatchRepository matchRepository;

    @BeforeEach
    void makeFiles() {
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        planSyncs();
    }

    // ---- A book that Moon+ knows ----

    @Test
    void aBookWithoutAHighlightFileGetsOneWithTheSizeOfTheBook() throws IOException {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "a note", NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, sent(2));

        assertThat(notes().header()).map(MoonAnnotationHeader::totalLength).contains(String.valueOf(Files.size(file)));
        assertThat(notes().records()).extracting(MoonAnnotationRecord::text, MoonAnnotationRecord::note).containsExactly(tuple(NAVY, "a note"), tuple(CITIZEN, ""));
        assertThat(in(NAVY).isAtSamePlaceAs(highlight(NAVY))).isTrue();
        assertThat(store.spareFiles).isEqualTo(99);
        assertThat(warnings()).isEmpty();
    }

    @Test
    void fromThenOnItIsLikeAnyOther() {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        assertThat(sync()).isEmpty();
        assertThat(pull()).isEmpty();

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        assertThat(syncOne().highlights()).isEqualTo(sent(1));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN);
        assertThat(store.spareFiles).as("the file is there").isEqualTo(99);

        moonHas(LATER_ON, in(NAVY).withNoteText("the phone's").withTime(LATER_ON.toEpochMilli()), in(CITIZEN));
        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);
        assertThat(annotations().getFirst().getNote()).isEqualTo("the phone's");
    }

    /** What the phone calls the book is only known from its own records, and the next highlight needs that. */
    @Test
    void theFileCanBeUsedAgainAfterItsOnlyHighlightWasDeletedHere() {
        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
        linkWithoutNotes();
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        annotationService.deleteAnnotation(id);
        syncOne();
        assertThat(notes().highlights()).isEmpty();

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);

        assertThat(syncOne().highlights()).isEqualTo(sent(1));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
    }

    @Test
    void turningItOnSendsWhatWaits() {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.NO_MOON_FILE);
        assertThat(store.find(NOTES)).isEmpty();

        settings.getHighlights().setCreateMoonFiles(true);
        signIn(userId, true);
        controller.saveSettings(settings);
        awaitSyncAll();

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(warnings()).isEmpty();
    }

    /** Moon+ can't import such a file. It is there, so it takes no spare one. */
    @Test
    void aFileWithOnlyDeletedNotesIsMadeUsable() throws IOException {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        moonHasOnlyDeleted(NOW, highlight(NAVY));
        link();
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.NO_MOON_FILE);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights).containsExactly(MoonSyncResult.APPLIED, sent(1));

        assertThat(notes().header()).map(MoonAnnotationHeader::totalLength).contains(String.valueOf(Files.size(file)));
        assertThat(notes().records()).extracting(MoonAnnotationRecord::kind).containsExactly(MoonAnnotationRecord.Kind.DELETED, MoonAnnotationRecord.Kind.HIGHLIGHT);
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(warnings()).isEmpty();
    }

    @Test
    void nothingIsMadeWithoutAHighlightThatCanBeSent() {
        linkWithoutNotes();
        assertThat(sync()).isEmpty();
        highlightHere("epubcfi(/6/998!/4/2,/1:0,/1:5)", "nowhere", "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, entry -> entry.highlights().leftOut()).containsExactly(MoonSyncResult.UNRESOLVABLE, 1);

        assertThat(store.find(NOTES)).isEmpty();
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(sync()).as("not again until something changes").isEmpty();
    }

    @Test
    void withoutASpareFileTheHistorySaysSoAndItIsMadeOnceThereIsOne() {
        store.spareFiles = 0;
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::problem)
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.NO_SPARE_FILES);
        assertThat(warnings()).extracting(MoonSyncWarning::kind, MoonSyncWarning::problem)
                .containsExactly(tuple(MoonWarningKind.HIGHLIGHTS_NOT_SENT, Problem.NO_SPARE_FILES));

        store.spareFiles = 1;
        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(notes().highlights()).hasSize(1);
        assertThat(warnings()).isEmpty();
    }

    /** The phone can have highlights that a new file wouldn't have, and that would look deleted then. It makes a whole one with its next change. */
    @Test
    void aFileThatWasDeletedIsNotMadeAgain() {
        moonHas(NOW, highlight(NAVY));
        link();
        pull();
        store.remove(NOTES);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights)
                .containsExactly(MoonSyncResult.NO_MOON_FILE, MoonHighlightChanges.waiting(1));

        assertThat(store.find(NOTES)).isEmpty();
        assertThat(annotations()).hasSize(2);
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);
    }

    @Test
    void neitherIsOneThatGrimmoryMade() {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        store.remove(NOTES);

        assertThat(syncOne().result()).isEqualTo(MoonSyncResult.NO_MOON_FILE);

        assertThat(store.find(NOTES)).isEmpty();
    }

    @Test
    void aFileThatMoonMakesMeanwhileIsUsed() {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        beforeWriting(1, () -> moonHas(SOON, highlight(CITIZEN)));

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN, NAVY);
        assertThat(store.spareFiles).isEqualTo(100);
    }

    @Test
    void aDryRunOnlySaysWhatItWouldSend() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights, MoonSyncHistoryEntry::dryRun)
                .containsExactly(MoonSyncResult.APPLIED, sent(1), true);

        assertThat(store.find(NOTES)).isEmpty();
        assertThat(store.spareFiles).isEqualTo(100);
    }

    // ---- A book that Moon+ doesn't know yet ----

    @Test
    void aHighlightStartsABookThatMoonDoesNotKnow() {
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(STARTED + ".an");
        assertThat(startedNotes(STARTED).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state, MoonBookLink::moonFileName).containsExactly(tuple(MoonLinkState.LINKED, STARTED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", "not sent", "dry run"})
    void nothingIsStartedUnlessFilesMayBeMade(String how) {
        switch (how) {
            case "off" -> settings.getHighlights().setCreateMoonFiles(false);
            case "not sent" -> settings.getHighlights().setToMoon(false);
            default -> settings.getRunning().setDryRun(true);
        }
        saveSettings();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertNothingDone();
    }

    @Test
    void neitherOpeningABookWithHighlightsNorDeletingTheLastOneStartsIt() {
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        assertThat(pull()).isEmpty();
        assertNothingDone();

        annotationService.deleteAnnotation(id);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertNothingDone();
    }

    /** Moon+ shows the highlights when the book is first opened there, and asks whether to go to the place. */
    @Test
    void readingOnSendsTheHighlightsToo() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        readOnTo(LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder(STARTED + ".po", STARTED + ".an");
        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        assertThat(warnings()).isEmpty();
    }

    @Test
    void aBookStartedByAHighlightGetsItsPositionOnceItIsReadOn() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertThat(store.find(STARTED + ".po")).isEmpty();

        readOnTo(LATER);

        assertThat(store.find(STARTED + ".po")).isPresent();
    }

    /** That there is a highlight file only says that the phone has the book when Moon+ made it. */
    @Test
    void itGetsNoPositionWhileBooksAreNotStarted() {
        startBooks(false);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        readOnTo(LATER);
        sync();

        assertThat(store.find(STARTED + ".po")).isEmpty();
    }

    /** As one that was copied there: Moon+'s own file shows the name. */
    @Test
    void theLinkGoesToTheNameThatThePhoneTurnsOutToHave() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        readOnTo(LATER);
        moonIsAt(bookFileName(), START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(bookFileName());
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
    }

    @Test
    void onceMoonHasWrittenToItTheNameIsKnown() {
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        moonHas(STARTED, SOON, startedNotes(STARTED).highlights().getFirst(), highlight(CITIZEN));
        folderListing.forget();
        pull();
        assertThat(annotations()).hasSize(2);
        moonIsAt(bookFileName(), START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(STARTED);
    }

    @Test
    void aFileOfGrimmorysIsStillNotMoonsAfterAnotherHighlight() {
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertThat(startedNotes(STARTED).highlights()).hasSize(2);
        moonIsAt(bookFileName(), START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(bookFileName());
        assertThat(notes().highlights()).hasSize(2);
    }

    /** The title was changed in between, so the phone gets another name than expected. */
    @Test
    void aDownloadUnderAnotherNameGetsTheHighlightsToo() {
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        transactionTemplate.executeWithoutResult(_ -> em.find(BookMetadataEntity.class, bookId).setTitle("Odysseus"));

        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, bookFileId, MOON));
        runPlanned(Duration.ZERO);

        assertThat(linkedTo()).containsExactly("Odysseus -.epub");
        assertThat(startedNotes("Odysseus -.epub").highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(store.spareFiles).isEqualTo(98);
    }

    @Test
    void theSettingsSayHowManySpareFilesAreLeft() {
        signIn(userId, true);
        assertThat(controller.getLinks().spareFiles()).isEqualTo(100);

        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        signIn(userId, true);
        assertThat(controller.getLinks().spareFiles()).as("of no interest").isNull();
    }

    // ---- Steps ----

    /** Moon+ has the book, but no highlight file of it. */
    private void linkWithoutNotes() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
    }

    private void startBooks(boolean on) {
        settings.getProgress().setEnabled(true);
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().setStartInMoon(on);
        saveSettings();
    }

    private void readOnTo(String place) {
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        readPage(userId, bookFileId, cfi(place), percent(place));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
    }

    private MoonAnnotationFile startedNotes(String moonFileName) {
        return MoonAnnotationFile.parse(store.read(moonFileName + ".an").orElseThrow());
    }

    private List<String> linkedTo() {
        return controller.getBookLinks(bookId).stream().map(MoonBookLink::moonFileName).toList();
    }

    private void assertNothingDone() {
        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(historyRepository.findAll()).isEmpty();
    }

    private static MoonHighlightChanges sent(int added) {
        return new MoonHighlightChanges(added, 0, 0, 0, 0, 0, 0, List.of());
    }
}
