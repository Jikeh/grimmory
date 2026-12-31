package org.booklore.service.moonsync;

import org.booklore.model.dto.CreateAnnotationRequest;
import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonHighlightChanges;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.moonsync.MoonSyncFailure;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.dto.moonsync.MoonSyncWarning;
import org.booklore.model.entity.AnnotationEntity;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.MoonBookMatchEntity;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.entity.MoonSyncHistoryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.MoonWarningKind;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.MoonBookMatchRepository;
import org.booklore.service.book.BookFileAttachmentService;
import org.booklore.service.book.BookFileDetachmentService;
import org.booklore.service.event.BookFileReplacedEvent;
import org.booklore.service.moonsync.position.epub.EpubPackage;
import org.booklore.service.moonsync.position.epub.MoonChapterAssembly;
import org.booklore.service.moonsync.position.epub.MoonChapterText;
import org.booklore.service.moonsync.position.epub.MoonRenderMode;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationHeader;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.InMemoryMoonStore;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.DigestUtils;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Grimmory makes Moon+'s highlight file for a book that has none, from a spare file. */
@DatabaseTest
class MoonHighlightFileDatabaseTest extends HighlightSyncDatabaseTest {

    /** What its file is called here, and so what it is started under. */
    private static final String STARTED = "Ulysses.epub";
    /** The name of a download from Grimmory's catalog. The book has no author. */
    private static final String DOWNLOADED = "Ulysses -.epub";

    private static final String BLOODY = "the bloody";

    @Autowired
    private MoonBookMatchRepository matchRepository;
    @Autowired
    private MoonHighlightService highlightService;
    @Autowired
    private MoonRenaming renaming;
    @Autowired
    private PhoneHighlights phoneHighlights;
    @Autowired
    private MoonMadeFiles madeFiles;
    @Autowired
    private BookFileDetachmentService detachmentService;
    @Autowired
    private BookFileAttachmentService attachmentService;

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
                .containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, sent(2, 0));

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
        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN);
        assertThat(store.spareFiles).as("the file is there").isEqualTo(99);

        moonHas(LATER_ON, in(NAVY).withNoteText("the phone's").withTime(LATER_ON.toEpochMilli()), in(CITIZEN));
        assertThat(syncOne().direction()).isEqualTo(MoonSyncDirection.TO_GRIMMORY);
        assertThat(annotations().getFirst().getNote()).isEqualTo("the phone's");
    }

    /** The file then only has Grimmory's record of the deleted one. */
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

        assertThat(syncOne().highlights()).isEqualTo(sent(1, 0));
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
        controller.saveSettings(settings, false);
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

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights).containsExactly(MoonSyncResult.APPLIED, sent(1, 0));

        assertThat(notes().header()).map(MoonAnnotationHeader::totalLength).contains(String.valueOf(Files.size(file)));
        assertThat(notes().records()).extracting(MoonAnnotationRecord::kind).containsExactly(MoonAnnotationRecord.Kind.DELETED, MoonAnnotationRecord.Kind.HIGHLIGHT);
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(warnings()).isEmpty();
    }

    /** Moon+ imports nothing without a header, and with one it would take such a record for a note. */
    @Test
    void aDeletedNoteOfTwoLinesIsLeftOutOfAFileThatIsMadeUsable() {
        store.write(NOTES, zipped("#\n" + lines(deleted(highlight(CITIZEN)).withRawNote("two\nlines")) + "#\n" + lines(deleted(highlight(BLOODY)))));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        sync();

        assertThat(notes().records()).filteredOn(MoonAnnotationRecord::isDeleted).singleElement().matches(record -> record.isAtSamePlaceAs(highlight(BLOODY)));
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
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

    /** That is how to undo starting a book. */
    @Test
    void noneIsMadeWhenThePositionWasDeleted() {
        startBooks(true);
        readOnTo(LATER);
        store.remove(STARTED + ".po");
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);

        assertThat(store.list()).isEmpty();
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);
    }

    @Test
    void theHighlightsGoOnceThePositionIsBack() {
        startBooks(true);
        readOnTo(LATER);
        store.remove(STARTED + ".po");
        highlightAndSync(NAVY, NOW);
        assertThat(store.list()).isEmpty();

        moonIsAt(STARTED, PLACE, 33.8, SOON);
        folderListing.forget();
        sync();

        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        assertThat(warnings()).isEmpty();
    }

    /** As when the library isn't mounted. */
    @Test
    void aBookWithoutHighlightsNeedsNoFileHere() throws IOException {
        linkWithoutNotes();
        Files.delete(file);

        assertThat(sync()).isEmpty();
        assertThat(warnings()).isEmpty();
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

    /** The phone has other settings than Grimmory assumes, which only shows in Moon+'s file. */
    @Test
    void theirPlacesAreThenThoseThatThePhoneCounts() {
        EpubPackage epub = EpubPackage.read(file);
        String untrimmed = MoonChapterText.of(MoonChapterAssembly.of(epub).chapter(CHAPTER).orElseThrow(), epub, new MoonRenderMode(false, false)).rendered(0).text();
        int assumed = shown().lastIndexOf(BLOODY);
        assertThat(untrimmed.lastIndexOf(BLOODY)).isNotEqualTo(assumed);
        linkWithoutNotes();
        highlightHere(converter.toSelection(CHAPTER, 0, assumed, BLOODY.length()).orElseThrow().cfi(), BLOODY, "#FACC15", null, NOW);
        beforeWriting(1, () -> moonHas(SOON, moved(highlight(CITIZEN), CHAPTER, 0, untrimmed.lastIndexOf(CITIZEN))));

        sync();

        assertThat(in(BLOODY).offset()).isEqualTo(untrimmed.lastIndexOf(BLOODY));
    }

    @Test
    void aDryRunOnlySaysWhatItWouldSend() {
        settings.getRunning().setDryRun(true);
        saveSettings();
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::highlights, MoonSyncHistoryEntry::dryRun)
                .containsExactly(MoonSyncResult.APPLIED, sent(1, 0), true);

        assertThat(store.find(NOTES)).isEmpty();
        assertThat(store.spareFiles).isEqualTo(100);
    }

    // ---- A book that Moon+ doesn't know yet ----

    @Test
    void aHighlightStartsABookThatMoonDoesNotKnow() {
        highlightAndSync(NAVY, NOW);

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
        highlightAndSync(NAVY, NOW);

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

    /** Those that are left were never sent, as from before this was turned on. */
    @Test
    void deletingOneOfSeveralStartsNothing() {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightAndSync(CITIZEN, NOW);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();

        annotationService.deleteAnnotation(id);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertNothingDone();

        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, SOON);
        annotationService.deleteAnnotation(annotations().getFirst().getId());
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertThat(linkedTo()).as("one was made, too").containsExactly(STARTED);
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
        highlightAndSync(NAVY, NOW);
        assertThat(store.find(STARTED + ".po")).isEmpty();

        readOnTo(LATER);

        assertThat(store.find(STARTED + ".po")).isPresent();
    }

    /** That there is a highlight file only says that the phone has the book when Moon+ made it. */
    @Test
    void itGetsNoPositionWhileBooksAreNotStarted() {
        startBooks(false);
        highlightAndSync(NAVY, NOW);

        readOnTo(LATER);
        sync();

        assertThat(store.find(STARTED + ".po")).isEmpty();
    }

    // ---- The name on the phone ----

    /** As when Grimmory wasn't told of a download: Moon+'s own file shows the name. */
    @Test
    void theLinkGoesToTheNameThatThePhoneTurnsOutToHave() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        readOnTo(LATER);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(startedNotes(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
    }

    @Test
    void onceMoonHasWrittenToItTheNameIsKnown() {
        highlightAndSync(NAVY, NOW);
        moonHas(STARTED, SOON, startedNotes(STARTED).highlights().getFirst(), highlight(CITIZEN));
        folderListing.forget();
        pull();
        assertThat(annotations()).hasSize(2);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(STARTED);
    }

    /** Moon+ uploads no position when nobody turned a page. */
    @Test
    void whenMoonOnlyWroteTheHighlightsTheNameIsKnownToo() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(STARTED);
        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        moonHas(STARTED, TOMORROW, highlight(NAVY), highlight(CITIZEN));
        sync();
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(STARTED);
    }

    /** It has written a highlight file under it, if only with deleted ones. */
    @Test
    void thatMoonKnowsTheNameIsNotForgottenWhenThePositionIsMade() {
        moonHasOnlyDeleted(bookFileName(), NOW, highlight(CITIZEN));
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        startBooks(true);
        readOnTo(LATER);
        assertThat(store.find(bookFileName() + ".po")).isPresent();
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(bookFileName());
    }

    @Test
    void aFileOfGrimmorysIsStillNotMoonsAfterAnotherHighlight() {
        highlightAndSync(NAVY, NOW);
        highlightAndSync(CITIZEN, SOON);
        assertThat(startedNotes(STARTED).highlights()).hasSize(2);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(startedNotes(DOWNLOADED).highlights()).hasSize(2);
    }

    @Test
    void aDownloadUnderAnotherNameGetsTheHighlightsToo() {
        highlightAndSync(NAVY, NOW);
        setTitle("Odysseus");

        downloadAndSync();

        assertThat(linkedTo()).containsExactly("Odysseus -.epub");
        assertThat(startedNotes("Odysseus -.epub").highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(store.spareFiles).isEqualTo(99);
    }

    /** Then the download couldn't bring the place and the highlights to the new name, and the next highlight does. */
    @Test
    void aHighlightBringsThePlaceToTheNewNameWhenTheDownloadCouldNot() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        readOnTo(LATER);
        setTitle("Odysseus");
        factory().failure = Problem.UNREACHABLE;
        downloadAndSync();
        factory().failure = null;
        assertThat(linkedTo()).containsExactly(STARTED);

        highlightAndSync(CITIZEN, SOON);

        assertThat(linkedTo()).containsExactly("Odysseus -.epub");
        assertThat(store.find("Odysseus -.epub.po")).isPresent();
        assertThat(startedNotes("Odysseus -.epub").highlights()).hasSize(2);
    }

    /** No spare file is used for a name that the phone doesn't have. */
    @ParameterizedTest
    @ValueSource(strings = {"sync all", "its page", "Sync now", "deleting one"})
    void turningItOnMakesTheFileUnderTheNameOfTheDownload(String how) {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        startBooks(true);
        readOnTo(LATER);
        assertThat(linkedTo()).containsExactly(STARTED);
        startBooks(false);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        long other = highlightAndSync(CITIZEN, NOW);
        setTitle("Odysseus");
        factory().failure = Problem.UNREACHABLE;
        downloadAndSync();
        factory().failure = null;
        folderListing.forget();
        assertThat(linkedTo()).containsExactly(STARTED);

        settings.getHighlights().setCreateMoonFiles(true);
        signIn(userId, true);
        if (how.equals("sync all")) {
            controller.saveSettings(settings, false);
            awaitSyncAll();
        } else {
            saveSettings();
            switch (how) {
                case "its page" -> pull();
                case "Sync now" -> sync();
                case "deleting one" -> {
                    annotationService.deleteAnnotation(other);
                    runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
                }
                default -> throw new IllegalArgumentException(how);
            }
        }

        assertThat(linkedTo()).containsExactly("Odysseus -.epub");
        assertThat(store.find(STARTED + ".an")).isEmpty();
        assertThat(startedNotes("Odysseus -.epub").highlights()).hasSize(how.equals("deleting one") ? 1 : 2);
    }

    /** It is still to ask about Moon+'s position, so nothing is renamed yet. */
    @Test
    void openingTheReaderMakesNoneUnderTheOldName() {
        startBooks(true);
        readOnTo(LATER);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        download();

        controller.syncHighlights(bookId, bookFileId);
        assertThat(store.list()).extracting(MoonFile::name).containsExactly(STARTED + ".po");

        pull();
        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
    }

    /** Only the highlight file waits, as it would get the name that the phone doesn't have. */
    @Test
    void aFolderThatCannotBeListedOnceDoesNotEndTheSyncOfAllBooks() {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        startBooks(true);
        readOnTo(LATER);
        startBooks(false);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        setTitle("Odysseus");
        factory().failure = Problem.UNREACHABLE;
        downloadAndSync();
        factory().failure = null;
        folderListing.forget();
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        MoonStore failing = mock(MoonStore.class, delegatesTo(store));
        doReturn(store.list()).doThrow(new MoonStoreException(Problem.RATE_LIMITED, "The test asked for it")).when(failing).list();
        factory().store = failing;
        signIn(userId, true);

        controller.syncAll();
        awaitSyncAll();

        assertThat(controller.getSyncAll()).matches(run -> run.done() == 1 && run.failed() == 1 && run.problem() == null);
        assertThat(store.find(STARTED + ".an")).isEmpty();

        factory().store = store;
        folderListing.forget();
        controller.syncAll();
        awaitSyncAll();

        assertThat(startedNotes("Odysseus -.epub").highlights()).hasSize(1);
        assertThat(warnings()).isEmpty();
    }

    /** Positions aren't sent, so the older copy's stays where it is. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theHighlightsOfADownloadGoThereAlsoWhenMoonKnowsAnOlderCopy(boolean isHighlightedBefore) {
        linkWithoutNotes();
        if (isHighlightedBefore) {
            highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
            downloadAndSync();
        } else {
            downloadAndSync();
            highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
            runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        }

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder(bookFileName() + ".po", DOWNLOADED + ".an");
        assertThat(startedNotes(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(store.spareFiles).isEqualTo(99);
    }

    /** Another book here has the very name that this one was downloaded under. */
    @Test
    void aNameThatIsTakenIsNotTriedWithEverySync() {
        startBooks(true);
        readOnTo(LATER);
        startBooks(false);
        transactionTemplate.executeWithoutResult(_ -> persistTwin("Odysseus -.epub", "Another"));
        moonIsAt("Odysseus -.epub", PLACE, 33.8, NOW);
        folderListing.forget();
        link();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        setTitle("Odysseus");
        downloadAndSync();
        assertThat(linkedTo()).containsExactly(STARTED);
        assertThat(store.list()).extracting(MoonFile::name).noneMatch(name -> name.endsWith(".an"));
        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_WAITING);

        assertThat(timesListedBy(() -> renaming.toNamesOnPhone(bookId, _ -> true, settings, _ -> List.of()))).isZero();
    }

    /** The same while nothing in Moon+'s folder shows that. */
    @Test
    void aNameThatAnotherBookHasTheBetterClaimToIsNotTriedWithEverySyncEither() {
        startBooks(true);
        readOnTo(LATER);
        startBooks(false);
        transactionTemplate.executeWithoutResult(_ -> persistTwin("Odysseus -.epub", "Another"));
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        setTitle("Odysseus");
        downloadAndSync();
        assertThat(linkedTo()).containsExactly(STARTED);

        renaming.toNamesOnPhone(bookId, _ -> true, settings, _ -> List.of());

        assertThat(timesListedBy(() -> renaming.toNamesOnPhone(bookId, _ -> true, settings, _ -> List.of()))).isZero();
        assertThat(store.list()).extracting(MoonFile::name).containsExactly(STARTED + ".po");
    }

    /** Nothing was made under the first name, so nothing has to be. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aBookThatCouldNotBeStartedAndIsRenamedIsStartedUnderItsNewName(boolean isRead) {
        startBooks(isRead);
        store.spareFiles = 0;
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        startOrGoOn(isRead, LATER);
        assertThat(linkedTo()).containsExactly(STARTED);
        nameHere("Odysseus.epub", "Ulysses", "Homer");
        store.spareFiles = 2;

        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, SOON);
        startOrGoOn(isRead, EVEN_LATER);

        assertThat(linkedTo()).containsExactly("Odysseus.epub");
        assertThat(store.list()).extracting(MoonFile::name)
                .containsExactlyInAnyOrder(isRead ? new String[]{"Odysseus.epub.po", "Odysseus.epub.an"} : new String[]{"Odysseus.epub.an"});
        assertThat(startedNotes("Odysseus.epub").highlights()).hasSize(2);
    }

    /** A file was made under that name, and nobody knows yet that the phone will have another one. */
    @Test
    void aBookThatWasStartedAndIsRenamedKeepsItsFile() {
        startBooks(true);
        highlightAndSync(NAVY, NOW);
        nameHere("Odysseus.epub", "Ulysses", "Homer");

        readOnTo(LATER);

        assertThat(linkedTo()).containsExactly(STARTED);
        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder(STARTED + ".po", STARTED + ".an");
    }

    // ---- Together with the position, and lost answers ----

    /** Both syncs are planned for the same time when the reader is closed. */
    @Test
    void theHighlightsCanGoThereWhileThePositionIsBeingMade() {
        startBooks(true);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        afterWriting(STARTED + ".po", () -> highlightService.sync(linkService.filesToSync(bookId, settings).getFirst(), settings));
        readOnTo(LATER);
        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).as("the phone doesn't have the other name").containsExactly(DOWNLOADED);
    }

    /** The same when there is a position already, and Google may not even say that it has the new one. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theHighlightsCanGoThereWhileThePositionIsBeingChanged(boolean isAnswerLost) {
        startBooks(true);
        readOnTo(LATER);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        afterWriting(STARTED + ".po", () -> {
            highlightService.sync(linkService.filesToSync(bookId, settings).getFirst(), settings);
            if (isAnswerLost) {
                throw new MoonStoreException(Problem.UNREACHABLE, "The test asked for it");
            }
        });
        readOnTo(EVEN_LATER);
        factory().store = store;
        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        moonIsAt(DOWNLOADED, START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).as("the phone doesn't have the other name").containsExactly(DOWNLOADED);
    }

    /** It can have opened the book before Grimmory's place was there, whichever file shows that first. */
    @Test
    void whenMoonWritesTheHighlightsFirstThePlaceIsUnknownToo() {
        highlightAndSync(NAVY, NOW);
        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));
        folderListing.forget();
        link();
        assertThat(matchRepository.findAll()).singleElement().matches(match -> !match.isPlaceUnknown());

        moonHas(STARTED, SOON, highlight(BLOODY));
        highlightService.sync(linkService.filesToSync(bookId, settings).getFirst(), settings);

        assertThat(matchRepository.findAll()).singleElement().matches(MoonBookMatchEntity::isPlaceUnknown);
    }

    /** Only a highlight file of Moon+'s own would say that the phone still has the book. */
    @Test
    void aPositionThatWasDeletedIsNotMadeAgainForGrimmorysHighlights() {
        startBooks(false);
        moonIsAt(STARTED, PLACE, 33.8, NOW);
        link();
        sync();
        highlightAndSync(NAVY, NOW);
        assertThat(startedNotes(STARTED).highlights()).hasSize(1);
        store.remove(STARTED + ".po");

        readOnTo(EVEN_LATER);

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(STARTED + ".an");
    }

    /** Google did it, and the answer got lost. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFileIsKnownAsGrimmorysAlsoWhenTheAnswerGotLost(boolean isThere) {
        if (isThere) {
            highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
            runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        }
        loseTheAnswer(STARTED + ".an");
        highlightAndSync(NAVY, SOON);
        assertThat(historyRepository.findAll()).extracting(MoonSyncHistoryEntity::getResult).contains(MoonSyncResult.FAILED);
        factory().store = store;
        folderListing.forget();
        sync();
        moonIsAt(bookFileName(), START, 0, TOMORROW);

        pull();

        assertThat(linkedTo()).containsExactly(bookFileName());
    }

    /** The one that got lost turns up after Grimmory has set out to make the file again. */
    @Test
    void aFileOfTheAttemptBeforeIsKnownAsGrimmorysToo() {
        linkWithoutNotes();
        MoonLinkedFile link = linkService.filesToSync(bookId, settings).getFirst();
        for (String content : List.of("the first", "the second")) {
            madeFiles.make(link, new InMemoryMoonStore(drive), NOTES, content.getBytes(UTF_8));
        }

        for (String content : List.of("the first", "the second")) {
            assertThat(madeFiles.areNotesAsMade(link, DigestUtils.md5DigestAsHex(content.getBytes(UTF_8)))).isTrue();
        }
    }

    /** Nothing was known of the highlight yet when it was deleted, only that it is in the file. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aHighlightThatIsDeletedAfterTheAnswerGotLostStaysDeleted(boolean isDeletedInMoon) {
        settings.getHighlights().setDeleteInMoon(isDeletedInMoon);
        saveSettings();
        linkWithoutNotes();
        loseTheAnswer(NOTES);
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        sync();
        factory().store = store;
        annotationService.deleteAnnotation(id);

        sync();
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyElementsOf(isDeletedInMoon ? List.of(CITIZEN) : List.of(NAVY, CITIZEN));
        moonHas(SOON, highlight(NAVY).withTime(NOW.toEpochMilli()), highlight(CITIZEN));
        sync();

        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN);
    }

    @Test
    void aDryRunCountsWhatWasDeletedAfterTheAnswerGotLost() {
        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
        linkWithoutNotes();
        loseTheAnswer(NOTES);
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        sync();
        factory().store = store;
        annotationService.deleteAnnotation(id);
        settings.getRunning().setDryRun(true);
        saveSettings();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::dryRun, entry -> entry.highlights().deleted()).contains(tuple(true, 1));

        assertThat(notes().highlights()).hasSize(2);
        assertThat(em.createQuery("SELECT COUNT(d) FROM MoonDeletedHighlightEntity d", Long.class).getSingleResult()).isZero();
    }

    /** Reading on looks at the position first. */
    @Test
    void aLostAnswerDoesNotStartTheBookEither() {
        startBooks(false);
        highlightAndSync(CITIZEN, NOW);
        loseTheAnswer(STARTED + ".an");
        highlightAndSync(NAVY, SOON);

        readOnTo(LATER);

        assertThat(store.find(STARTED + ".po")).isEmpty();
    }

    // ---- The size of the book ----

    /** As after Grimmory wrote another cover into it. Until the download, the phone can have the old one. */
    @Test
    void aDownloadBringsTheSizeUpToDate() throws IOException {
        highlightAndSync(NAVY, NOW);
        long before = Files.size(file);
        enlargeBook();
        highlightAndSync(CITIZEN, SOON);
        assertThat(sizeIn(STARTED)).isEqualTo(before);

        downloadAndSync();

        assertThat(sizeIn(DOWNLOADED)).isEqualTo(Files.size(file));
        assertThat(startedNotes(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY, CITIZEN);
        assertThat(store.spareFiles).isEqualTo(99);
        MoonFile corrected = store.find(DOWNLOADED + ".an").orElseThrow();
        downloadAndSync();
        assertThat(sync()).isEmpty();
        assertThat(store.find(DOWNLOADED + ".an")).contains(corrected);
    }

    @Test
    void aDownloadThatBringsThePositionBringsTheSizeToo() throws IOException {
        startBooks(true);
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        highlightAndSync(NAVY, NOW);
        assertThat(store.find(STARTED + ".po")).isEmpty();
        enlargeBook();

        downloadAndSync();

        assertThat(store.find(DOWNLOADED + ".po")).isPresent();
        assertThat(sizeIn(DOWNLOADED)).isEqualTo(Files.size(file));
    }

    /** It is on the phone already, so nothing has to be imported. */
    @Test
    void aDownloadLeavesAFileOfMoonsOwnAlone() throws IOException {
        moonHas(DOWNLOADED, NOW, highlight(NAVY));
        link();
        pull();
        MoonFile before = store.find(DOWNLOADED + ".an").orElseThrow();
        enlargeBook();

        downloadAndSync();

        assertThat(store.find(DOWNLOADED + ".an")).contains(before);
    }

    /** Also when it was changed here after the download: the phone has it as it was. */
    @Test
    void aNewFileHasTheSizeThatTheBookHadWhenItWasDownloaded() throws IOException {
        long downloaded = Files.size(file);
        download();
        enlargeBook();

        highlightAndSync(NAVY, NOW);

        assertThat(sizeIn(DOWNLOADED)).isEqualTo(downloaded);
    }

    @Test
    void theSizeIsBroughtUpToDateLaterWhenTheDownloadCouldNotDoThat() throws IOException {
        highlightAndSync(NAVY, NOW);
        enlargeBook();
        factory().failure = Problem.UNREACHABLE;
        downloadAndSync();
        factory().failure = null;
        assertThat(sizeIn(STARTED)).isNotEqualTo(Files.size(file));

        sync();

        assertThat(sizeIn(DOWNLOADED)).isEqualTo(Files.size(file));
        assertThat(warnings()).isEmpty();
    }

    /** As when someone copied the file to the phone after all. */
    @Test
    void theSizeThatMoonSaysLaterCounts() throws IOException {
        highlightAndSync(NAVY, NOW);
        enlargeBook();
        downloadAndSync();
        moonHas(DOWNLOADED, TOMORROW, startedNotes(DOWNLOADED).highlights().getFirst());
        long said = sizeIn(DOWNLOADED);
        assertThat(said).isNotEqualTo(Files.size(file));

        highlightAndSync(CITIZEN, TOMORROW);

        assertThat(startedNotes(DOWNLOADED).highlights()).hasSize(2);
        assertThat(sizeIn(DOWNLOADED)).isEqualTo(said);
    }

    /** Moon+ adds a random number to it. */
    @Test
    void theSizeOfADownloadCountsForALongNameToo() throws IOException {
        String name = "x".repeat(100) + "42.epub";
        setTitle("x".repeat(150));
        long downloaded = Files.size(file);
        download();
        moonIsAt(name, PLACE, 33.8, NOW);
        link();
        enlargeBook();

        highlightAndSync(NAVY, NOW);

        assertThat(sizeIn(name)).isEqualTo(downloaded);
    }

    /** It says no size, so what was known before counts: that of the download, or what Moon+ said after it. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFileWithOnlyDeletedNotesDoesNotChangeWhatIsKnownOfTheSize(boolean hasSaidIt) throws IOException {
        long expected = Files.size(file);
        download();
        if (hasSaidIt) {
            moonHas(DOWNLOADED, LATER_ON, highlight(NAVY));
            expected = sizeIn(DOWNLOADED);
            link();
            sync();
        }
        enlargeBook();
        moonHasOnlyDeleted(DOWNLOADED, TOMORROW, highlight(NAVY));
        folderListing.forget();
        link();
        sync();

        highlightAndSync(CITIZEN, TOMORROW);

        assertThat(startedNotes(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(CITIZEN);
        assertThat(sizeIn(DOWNLOADED)).isEqualTo(expected);
    }

    /** As when there are no spare files left. The file is there, so none is needed. */
    @Test
    void theSizeIsAlsoBroughtUpToDateOnceThisIsTurnedOff() throws IOException {
        highlightAndSync(NAVY, NOW);
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        enlargeBook();
        downloadAndSync();

        sync();

        assertThat(sizeIn(DOWNLOADED)).isEqualTo(Files.size(file));
    }

    /** Also when that was while no files were made. */
    @Test
    void theSizeThatMoonSaidBeforeThisWasTurnedOnCounts() {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        download();
        moonHas(DOWNLOADED, TOMORROW, highlight(CITIZEN));
        link();
        long said = sizeIn(DOWNLOADED);
        // Another one than when it was downloaded.
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonDownloadEntity d SET d.fileSize = 5 WHERE d.fileSize IS NOT NULL").executeUpdate());
        highlightAndSync(NAVY, TOMORROW);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();

        sync();

        assertThat(startedNotes(DOWNLOADED).highlights()).hasSize(2);
        assertThat(sizeIn(DOWNLOADED)).isEqualTo(said);
    }

    /** It left that in Moon+'s file when it wrote to it, but didn't write it down. */
    @Test
    void theSizeThatMoonSaidToAnOlderVersionCounts() throws IOException {
        settings.getHighlights().setCreateMoonFiles(false);
        saveSettings();
        moonHas(NOW, highlight(CITIZEN));
        link();
        long said = sizeIn(bookFileName());
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        sync();
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonBookMatchEntity m SET m.phoneSize = NULL, m.phoneSizeAt = NULL").executeUpdate());
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        sync();

        enlargeBook();
        moonHasOnlyDeleted(LATER_ON, highlight(CITIZEN));
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, LATER_ON);
        sync();

        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).contains(BLOODY);
        assertThat(sizeIn(bookFileName())).isEqualTo(said);
    }

    // ---- In another book, or linked anew ----

    /** Then the book is linked anew, and to the same file. */
    @ParameterizedTest
    @ValueSource(strings = {"nothing", "a position", "deleted highlights"})
    void aFileIsStillGrimmorysAfterTheBookWasReplaced(String inMoon) throws IOException {
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        download();
        switch (inMoon) {
            case "a position" -> moonIsAt(DOWNLOADED, PLACE, 33.8, NOW);
            case "deleted highlights" -> moonHasOnlyDeleted(DOWNLOADED, NOW, highlight("British navy"));
            default -> assertThat(store.list()).isEmpty();
        }
        folderListing.forget();
        link();
        highlightAndSync(NAVY, NOW);
        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));
        assertThat(matchRepository.findAll()).isEmpty();
        enlargeBook();
        download();

        highlightAndSync(CITIZEN, SOON);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(sizeIn(DOWNLOADED)).isEqualTo(Files.size(file));
        assertThat(known()).hasSize(2).as("says nothing about how the phone counts characters").allMatch(MoonHighlightEntity::isMadeHere);

        // The phone never got them.
        moonHas(DOWNLOADED, TOMORROW, highlight(BLOODY));
        sync();
        assertThat(annotations()).hasSize(3);
        assertThat(startedNotes(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(BLOODY, NAVY, CITIZEN);
    }

    /** Positions go by it, too, and can be synced before the highlights are known again. */
    @Test
    void grimmorysOwnFileDoesNotShowHowThePhoneCounts() {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        highlightRepository.deleteAll();
        MoonLinkedFile link = linkService.filesToSync(bookId, settings).getFirst();
        assertThat(phoneHighlights.among(notes().records(), notesFile().md5(), link)).isEmpty();

        moonHas(SOON, in(NAVY));
        assertThat(phoneHighlights.among(notes().records(), notesFile().md5(), link)).hasSize(1);
    }

    /** What is only in Grimmory's own file isn't in Moon+. */
    @Test
    void aDeletedHighlightDoesNotComeBackFromGrimmorysOwnFile() {
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightAndSync(CITIZEN, NOW);
        annotationService.deleteAnnotation(id);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));

        highlightAndSync(BLOODY, SOON);

        assertThat(linkedTo()).containsExactly(STARTED);
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactly(CITIZEN, BLOODY);
    }

    @Test
    void theHighlightsInGrimmorysOwnFileComeAlongToAnotherBook() {
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        long id = highlightHere(cfiOf(NAVY), NAVY, "#FACC15", "a note", NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        syncOne();
        signIn(userId, true);
        long newBook = moveToAnotherBook();

        controller.pullBook(newBook);
        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText, AnnotationEntity::getNote)
                .containsExactlyInAnyOrder(tuple(NAVY, "a note"), tuple(CITIZEN, null));
        assertThat(annotations()).hasSize(2);

        // The phone never got them.
        moonHas(SOON, highlight(BLOODY));
        controller.pullBook(newBook);
        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);

        // Back again, which deletes the other book with its highlights.
        annotationService.deleteAnnotation(id);
        attachmentService.attachBookFiles(bookId, List.of(newBook), false);
        pull();
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);
    }

    @Test
    void theyAlsoComeAlongWhenNoHighlightCameHereBefore() {
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        assertThat(sync()).isEmpty();
        signIn(userId, true);

        long newBook = moveToAnotherBook();
        controller.pullBook(newBook);

        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText).containsExactly(NAVY);
    }

    /** That one is still to be seen once highlights come here again. */
    @Test
    void theyAlsoComeAlongFromAMoveWhileNoneCameHere() {
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        settings.getHighlights().setToGrimmory(false);
        saveSettings();
        signIn(userId, true);
        long newBook = moveToAnotherBook();
        controller.pullBook(newBook);
        assertThat(annotationsOf(newBook)).isEmpty();

        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        controller.pullBook(newBook);

        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText).containsExactly(NAVY);
    }

    /** It was linked anew in the meantime, so only the file itself still says which book its highlights are of. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theyComeAlongToABookThatIsLinkedAnewToo(boolean isBroughtHere) {
        settings.getHighlights().setToGrimmory(isBroughtHere);
        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
        addAnotherFile(BookFileType.MOBI);
        highlightAndSync(NAVY, NOW);
        signIn(userId, true);
        long newBook = moveToAnotherBook();
        eventPublisher.publishEvent(new BookFileReplacedEvent(bookFileId, "another book"));
        folderListing.forget();
        link();
        assertThat(controller.getBookLinks(newBook)).extracting(MoonBookLink::moonFileName).containsExactly(STARTED);

        for (String text : List.of(CITIZEN, BLOODY)) {
            highlightIn(newBook, text);
            controller.syncBook(newBook);
        }

        assertThat(startedNotes(STARTED).highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);
        assertThat(annotationsOf(newBook)).hasSize(isBroughtHere ? 3 : 2);
    }

    /** Which book they are of is written down before the file is. */
    @Test
    void theHighlightsAlsoComeAlongToAnotherBookAfterTheAnswerGotLost() {
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        loseTheAnswer(NOTES);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        sync();
        factory().store = store;
        signIn(userId, true);
        long newBook = moveToAnotherBook();

        controller.pullBook(newBook);

        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText).containsExactly(NAVY);
    }

    /** Moved while Grimmory wasn't watching, a book comes back as another one. What it was before stays in the trash, or is gone. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFileIsStillGrimmorysWhenItsBookComesBackAsAnotherOne(boolean isTrashEmptied) {
        settings.getHighlights().setDeleteInGrimmory(true);
        startBooks(true);
        readOnTo(LATER);
        highlightAndSync(NAVY, NOW);
        long again = transactionTemplate.execute(_ -> {
            em.find(BookEntity.class, bookId).setDeleted(true);
            return persistTwin(bookFileName(), "Ulysses");
        });
        if (isTrashEmptied) {
            transactionTemplate.executeWithoutResult(_ -> em.createQuery("DELETE FROM BookFileEntity f WHERE f.id = :id").setParameter("id", bookFileId).executeUpdate());
        }
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE BookFileEntity f SET f.fileSubPath = '' WHERE f.book.id = :id").setParameter("id", again)
                .executeUpdate());
        folderListing.forget();
        link();
        signIn(userId, true);
        assertThat(controller.getBookLinks(again)).extracting(MoonBookLink::moonFileName).containsExactly(STARTED);

        controller.syncBook(again);
        highlightIn(again, CITIZEN);
        controller.syncBook(again);
        assertThat(annotationsOf(again)).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN);
        long fileOfNow = linkService.filesToSync(again, settings).getFirst().bookFileId();
        assertThat(store.list()).hasSize(2).allMatch(file -> madeFiles.madeFor(userId).apply(file) == fileOfNow);

        // The phone never took them.
        moonHas(STARTED, TOMORROW, highlight(BLOODY));
        controller.syncBook(again);
        assertThat(annotationsOf(again)).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);
    }

    /** Nobody deleted that highlight itself, and the phone keeps it. */
    @Test
    void oneOfAnotherBookIsNotTakenForDeletedOnceTheFileIsBack() {
        settings.getHighlights().setToGrimmory(false);
        settings.getHighlights().setDeleteInMoon(true);
        saveSettings();
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        syncOne();
        signIn(userId, true);
        long newBook = moveToAnotherBook();
        highlightIn(newBook, CITIZEN);
        controller.pullBook(newBook);
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, CITIZEN);

        attachmentService.attachBookFiles(bookId, List.of(newBook), false);
        highlightHere(cfiOf(BLOODY), BLOODY, "#FACC15", null, SOON);
        sync();
        assertThat(notes().highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);

        settings.getHighlights().setToGrimmory(true);
        saveSettings();
        pull();
        assertThat(annotations()).extracting(AnnotationEntity::getText).containsExactlyInAnyOrder(NAVY, CITIZEN, BLOODY);
    }

    @Test
    void whatWasDeletedAfterTheMoveStaysDeleted() {
        addAnotherFile(BookFileType.MOBI);
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        highlightHere(cfiOf(CITIZEN), CITIZEN, "#FACC15", null, NOW);
        syncOne();
        signIn(userId, true);
        long newBook = moveToAnotherBook();
        controller.pullBook(newBook);

        annotationService.deleteAnnotation(annotationsOf(newBook).stream().filter(one -> one.getText().equals(NAVY)).findFirst().orElseThrow().getId());
        controller.pullBook(newBook);
        controller.pullBook(newBook);

        assertThat(annotationsOf(newBook)).extracting(AnnotationEntity::getText).containsExactly(CITIZEN);
    }

    // ---- Failures, and the settings ----

    /** As when the library isn't mounted. It is about sending, as Moon+ has nothing to bring here. */
    @Test
    void whenTheBookCannotBeReadItsHighlightsAreNotSent() throws IOException {
        linkWithoutNotes();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        Files.delete(file);

        assertThat(syncOne()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result).containsExactly(MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED);

        assertThat(warnings()).extracting(MoonSyncWarning::kind).containsExactly(MoonWarningKind.HIGHLIGHTS_NOT_SENT);
        assertThat(store.spareFiles).isEqualTo(100);
    }

    /** Only highlights may be sent there, so it wasn't a position that failed. */
    @Test
    void aFailureAfterADownloadIsAboutTheHighlights() {
        highlightAndSync(NAVY, NOW);
        setTitle("Odysseus");
        factory().failure = Problem.UNREACHABLE;

        downloadAndSync();

        verify(messaging).convertAndSendToUser(eq("pulling"), eq(Topic.MOON_SYNC_FAILED.getPath()), eq(new MoonSyncFailure("Odysseus",
                MoonSyncKind.HIGHLIGHTS, MoonSyncDirection.TO_MOON, MoonSyncResult.FAILED, Problem.UNREACHABLE, "Odysseus -.epub")));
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

    /** @param step after which the folder is still known from the last look */
    private int timesListedBy(Runnable step) {
        folderListing.recent(MoonBookLinkService.connection(settings.getConnection()));
        AtomicInteger listed = new AtomicInteger();
        factory().store = mock(MoonStore.class, delegatesTo(store));
        doAnswer(_ -> {
            listed.incrementAndGet();
            return store.list();
        }).when(factory().store).list();
        step.run();
        return listed.get();
    }

    /** With another file of the book left behind. */
    private long moveToAnotherBook() {
        return detachmentService.detachBookFile(bookId, bookFileId, false).newBook().getId();
    }

    private void highlightIn(long book, String text) {
        annotationService.createAnnotation(CreateAnnotationRequest.builder().bookId(book).cfi(cfiOf(text)).text(text).color("#FACC15").build());
    }

    private long highlightAndSync(String text, Instant at) {
        long id = highlightHere(cfiOf(text), text, "#FACC15", null, at);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        return id;
    }

    private void downloadAndSync() {
        download();
        runPlanned(Duration.ZERO);
    }

    /** By more than Moon+ puts up with. */
    private void enlargeBook() throws IOException {
        byte[] picture = new byte[150_000];
        new Random(1).nextBytes(picture);
        try (FileSystem book = FileSystems.newFileSystem(file)) {
            Files.write(book.getPath("cover.jpg"), picture);
        }
    }

    private void startOrGoOn(boolean isRead, String place) {
        if (isRead) {
            readOnTo(place);
        } else {
            runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        }
    }

    private void startBooks(boolean on) {
        settings.getProgress().setEnabled(true);
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().setStartInMoon(on);
        saveSettings();
    }

    private List<AnnotationEntity> annotationsOf(long id) {
        return annotationRepository.findByBookIdAndUserIdOrderByCreatedAtDesc(id, userId);
    }

    private MoonAnnotationFile startedNotes(String moonFileName) {
        return MoonAnnotationFile.parse(store.read(moonFileName + ".an").orElseThrow());
    }

    private long sizeIn(String moonFileName) {
        return Long.parseLong(startedNotes(moonFileName).header().orElseThrow().totalLength());
    }

    private void assertNothingDone() {
        assertThat(store.list()).isEmpty();
        assertThat(matchRepository.findAll()).isEmpty();
        assertThat(historyRepository.findAll()).isEmpty();
    }
}
