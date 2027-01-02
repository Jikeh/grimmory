package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.entity.MoonHighlightEntity;
import org.booklore.model.entity.MoonMadeFileEntity;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.event.OpdsDownloadEvent;
import org.booklore.service.moonsync.matching.MoonMatches;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.assertj.core.groups.Tuple;
import org.booklore.test.DatabaseTest;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** Moon+ downloads a book that is linked to an older copy on the phone, or that was started here: its files get the name of the download. */
@DatabaseTest
class MoonRenamingDatabaseTest extends HighlightSyncDatabaseTest {

    /** The older copy's, as the file here. */
    private static final String OLD = "Ulysses.epub";
    /** Moon+'s name for a download of the book, which has no author. */
    private static final String DOWNLOADED = "Ulysses -.epub";
    /** In another chapter, and far on. */
    private static final String FURTHEST = "18@0#0";
    private static final String BLOODY = "the bloody";
    private static final String PHONE = "1738611943423";

    @Autowired
    MoonRenaming renaming;

    @BeforeEach
    void syncEverything() {
        settings.getProgress().setEnabled(true);
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getHighlights().setToMoon(true);
        saveSettings();
        planSyncs();
    }

    // ---- The position ----

    @Test
    void theFileOfAnOlderCopyGetsTheNameOfTheDownload() {
        synced(PLACE);

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");
        assertThat(position(DOWNLOADED).serialize()).contains("*" + PLACE + ":");
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(sync()).as("both sides are still in step").isEmpty();
        assertThat(entriesAboutTheLink()).containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED, DOWNLOADED));
    }

    /** Moon+ doesn't ask about a position of its own. */
    @Test
    void theRenamedPositionIsFromGrimmory() {
        synced(PLACE);
        assertThat(position(OLD).deviceId()).isEqualTo(PHONE);

        downloadAndSync();

        assertThat(position(DOWNLOADED).deviceId()).isNotEqualTo(PHONE);
    }

    @Test
    void whatWasReadInTheOlderCopySinceIsTakenOverFirst() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);

        downloadAndSync();

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(position(DOWNLOADED).serialize()).contains("*" + EVEN_LATER + ":");
    }

    @Test
    void whatWasReadHereSinceIsInTheRenamedFile() {
        synced(PLACE);
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON);

        downloadAndSync();

        assertThat(position(DOWNLOADED).serialize()).contains("*" + LATER + ":");
    }

    /** Who closes the book in Moon+ and then downloads it has it upload the place meanwhile. Whenever that is, by the times that Grimmory looks for the file. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    void whatMoonWritesWhileTheFileIsRenamedIsNotLost(int look) {
        synced(PLACE);
        AtomicInteger looks = new AtomicInteger();
        MoonStore wrapped = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            Optional<MoonFile> found = store.find(call.getArgument(0));
            if (call.getArgument(0).equals(OLD + ".po") && looks.incrementAndGet() == look) {
                moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
            }
            return found;
        }).when(wrapped).find(any());
        factory().store = wrapped;

        downloadAndSync();
        factory().store = store;
        folderListing.forget();
        assertThat(looks).as("the moments that this plays").hasValueGreaterThanOrEqualTo(look);
        sync();

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(position(DOWNLOADED).serialize()).contains("*" + EVEN_LATER + ":");
    }

    /** Moon+ makes a new file for it then. */
    @Test
    void theOlderCopyIsNotSyncedAnyMore() {
        synced(PLACE);
        downloadAndSync();

        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        link();
        assertThat(pull()).isEmpty();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        signIn(userId, true);
        assertThat(controller.getLinks().unlinked()).containsExactly(new UnlinkedMoonBook(OLD, MoonMatches.Reason.OTHER_COPY));
    }

    @Test
    void theDownloadSyncsLikeAnyOtherBook() {
        synced(PLACE);
        downloadAndSync();

        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        moonIsAt(DOWNLOADED, FAR_BACK, 6, LATER_ON);
        assertThat(pullOne().result()).as("someone went back there").isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Moon+ was faster than Grimmory, so it didn't ask, and someone has read on from the start. */
    @Test
    void aDownloadThatWasOpenedWithoutKnowingThePlaceDoesNotLoseIt() {
        synced(PLACE);
        downloadAndSync();

        moonIsAt(DOWNLOADED, FAR_BACK, 6, SOON);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void whatIsStillToBeChosenStaysThat() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        MoonSyncHistoryEntry skipped = controller.getBookChoices(bookId).skipped().getFirst();
        assertThat(controller.keepGrimmory(bookId, skipped.id())).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT, MoonSyncResult.APPLIED);
        assertThat(position(DOWNLOADED).serialize()).contains("*" + PLACE + ":");
    }

    /** Moon+ opened it before the renamed file was there, or someone cancelled its question. */
    @Test
    void whatIsStillToBeChosenStaysThatWhenTheDownloadIsOpenedAtItsStart() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FURTHEST, 60, SOON);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APART);
        downloadAndSync();

        moonIsAt(DOWNLOADED, START, 0, LATER_ON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.BACKWARDS);
        assertThat(position(DOWNLOADED).serialize()).contains("*" + START + ":");
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
    }

    /** As when Google couldn't be reached right after the download. */
    @ParameterizedTest
    @ValueSource(strings = {"the page", "sync now", "sync all", "reading"})
    void whatTheDownloadCouldNotDoIsDoneLater(String how) {
        synced(PLACE);
        download();
        assertThat(linkedTo()).containsExactly(OLD);

        syncBy(how);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");
    }

    /** It was cancelled, or isn't on the phone any more, or was made with a version of Grimmory that renamed nothing. Whoever opens it all the same is asked then. */
    @Test
    void aDownloadFromLongAgoTakesNothingAwayFromACopyThatMoonWroteTo() {
        synced(PLACE);
        download();
        downloadWasDaysAgo();

        sync();
        syncAll();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(OLD + ".po");

        moonIsAt(DOWNLOADED, FURTHEST, 60, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APART);
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** One of its files keeps its name when that isn't sent, but says nothing of what was read since. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aDownloadStaysLinkedUntilTheOlderCopyIsRead(boolean positionsAreSent) {
        settings.getProgress().getExactToMoon().setEpub(positionsAreSent);
        settings.getHighlights().setToMoon(!positionsAreSent);
        saveSettings();
        Instant longBefore = NOW.minus(Duration.ofDays(3));
        grimmoryIsAt(cfi(PLACE), percent(PLACE), longBefore);
        moonIsAt(FURTHEST, 60, longBefore);
        moonHas(longBefore, highlight(NAVY));
        link();
        assertThat(pull()).extracting(MoonSyncHistoryEntry::result).contains(MoonSyncResult.APART);
        downloadAndSync();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        List<String> files = names();
        downloadWasDaysAgo();

        syncAll();
        syncAll();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).isEqualTo(files);
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
    }

    /** The phone can only have the older copy, whatever was downloaded once. Until the download is opened after all. */
    @Test
    void aBookStartedForADownloadFromLongAgoGoesToTheCopyThatIsRead() {
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        download();
        downloadWasDaysAgo();
        readOnTo(LATER);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");

        moonIsAt(OLD, FURTHEST, 60, TOMORROW);
        sync();
        syncAll();
        sync();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(controller.getBookChoices(bookId).skipped()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APART);
        assertThat(entriesAboutTheLink()).isEmpty();

        moonIsAt(DOWNLOADED, FURTHEST, 60, TOMORROW.plusSeconds(60));
        sync();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** An older version of Grimmory only wrote down that it was downloaded. */
    @Test
    void aDownloadOfUnknownTimeIsLongAgo() {
        synced(PLACE);
        download();
        downloadWasAt(null);

        sync();
        syncAll();
        assertThat(linkedTo()).containsExactly(OLD);

        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, SOON);
        syncAll();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** Nothing says that the phone has another copy of it. */
    @Test
    void aBookThatOnlyGrimmoryWroteToGetsTheNameOfAnyDownload() {
        settings.getProgress().setStartInMoon(true);
        saveSettings();
        readOnTo(LATER);
        assertThat(names()).containsExactly(OLD + ".po");
        download();
        downloadWasDaysAgo();

        sync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");
    }

    @Test
    void downloadingItAgainCountsAtOnce() {
        synced(PLACE);
        download();
        downloadWasDaysAgo();
        sync();
        assertThat(linkedTo()).containsExactly(OLD);

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");
    }

    /** For someone who didn't keep the download, and reads on in the older copy. If Moon+ had opened the download, they have to delete its files first. */
    @ParameterizedTest
    @CsvSource({"true, false, true, true", "false, false, true, true", "false, true, true, true", "false, true, true, false", "false, true, false, true"})
    void theOlderCopyIsSyncedAgainWhenTheDownloadIsNotRead(boolean wasOpened, boolean hasNotes, boolean positionsAreSent, boolean highlightsAreSent) {
        settings.getProgress().getExactToMoon().setEpub(positionsAreSent);
        settings.getHighlights().setToMoon(highlightsAreSent);
        saveSettings();
        synced(PLACE);
        if (hasNotes) {
            moonHas(NOW, highlight(NAVY));
            pull();
        }
        downloadAndSync();
        downloadWasDaysAgo();
        if (wasOpened) {
            moonIsAt(DOWNLOADED, PLACE, 33.8, SOON);
            sync();
            store.remove(DOWNLOADED + ".po");
        }
        moonIsAt(OLD, EVEN_LATER, 35.7, LATER_ON);
        if (hasNotes) {
            moonHas(OLD, LATER_ON, highlight(NAVY), highlight(CITIZEN));
        }
        folderListing.forget();

        syncAll();
        syncAll();

        assertThat(annotations()).extracting(one -> one.getText()).containsExactlyInAnyOrderElementsOf(hasNotes ? List.of(NAVY, CITIZEN) : List.of());

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).contains(OLD + ".po");
        assertThat(controller.getBookHistory(bookId, null).entries()).extracting(MoonSyncHistoryEntry::moonFileName).contains(OLD);
    }

    @Test
    void whenTheAnswerGetsLostTheNextSyncKnowsTheFile() {
        synced(PLACE);
        loseTheAnswerToRenaming(".po");
        downloadAndSync();
        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");

        factory().store = store;
        folderListing.forget();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.FAILED);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(controller.getBookChoices(bookId).skipped()).isEmpty();
    }

    @Test
    void aFolderThatMayOnlyBeReadKeepsTheOlderCopyInSync() {
        synced(PLACE);
        store.readOnly = true;
        downloadAndSync();
        assertThat(failures()).containsExactly(tuple(MoonSyncDirection.TO_MOON, Problem.READ_ONLY, DOWNLOADED));

        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        pull();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(failures()).as("not with every sync").hasSize(1);
    }

    /** Then nothing may be renamed, but once the download was read, that is the copy to go by. */
    @Test
    void whereNothingIsSentTheLinkGoesToTheDownloadOnceMoonHasReadIt() {
        settings.getProgress().getExactToMoon().setEpub(false);
        settings.getHighlights().setToMoon(false);
        saveSettings();
        synced(PLACE);
        downloadAndSync();
        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(OLD + ".po");

        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, SOON);
        pull();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** The link stays where the files are, or it would go back and forth with each look at the folder. */
    @Test
    void whereNothingMayBeRenamedTheOlderCopyStaysInSyncUntilMoonHasReadTheDownload() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);

        downloadAndSync();
        syncAll();
        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        syncAll();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(entriesAboutTheLink()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));

        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, LATER_ON);
        pull();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** As when the renaming failed, and the download was opened before the next sync. */
    @ParameterizedTest
    @ValueSource(strings = {"the download", "the page", "sync now", "sync all"})
    void whatIsNewInTheOlderCopyIsNotLostWhenMoonHasReadTheDownloadAlready(String how) {
        synced(PLACE);
        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        moonHas(OLD, SOON, highlight(NAVY));
        moonIsAt(DOWNLOADED, FURTHEST, 60, LATER_ON);
        download();

        syncBy(how);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(only().getText()).isEqualTo(NAVY);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(controller.getBookChoices(bookId).skipped()).extracting(MoonSyncHistoryEntry::result).as("the place in the download").containsExactly(MoonSyncResult.APART);
    }

    /** The reader asks about its place first, and closing it isn't an answer. */
    @Test
    void whatIsNewInTheOlderCopyIsNotLostWhenTheBookIsOnlyOpenedHere() {
        synced(PLACE);
        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        moonIsAt(DOWNLOADED, FURTHEST, 60, LATER_ON);
        download();
        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi(PLACE), null, percent(PLACE), false))).isPresent();
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));

        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);
        assertThat(linkedTo()).as("until someone decides").containsExactly(OLD);

        sync();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(controller.getBookChoices(bookId).skipped()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APART);
    }

    /** There the link only changes when the folder is looked at, so the older copy is synced first, and the download with the next sync. */
    @Test
    void whatIsNewInTheOlderCopyIsNotLostWhereNothingIsSentEither() {
        settings.getProgress().getExactToMoon().setEpub(false);
        settings.getHighlights().setToMoon(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(OLD, EVEN_LATER, 35.7, SOON);
        moonHas(OLD, SOON, highlight(NAVY));
        moonIsAt(DOWNLOADED, FURTHEST, 60, LATER_ON);
        download();

        syncAll();
        assertThat(only().getText()).isEqualTo(NAVY);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));

        pull();
        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** No sync will ever do anything with it. It isn't a position, one in a PDF, or a highlight file that isn't one. */
    @ParameterizedTest
    @CsvSource({".po, no position, true", ".po, 1738611943423*5:12.3%, true", ".po, no position, false", ".po, 1738611943423*5:12.3%, false", ".an, no notes, false"})
    void whatCannotBeReadInTheOlderCopyDoesNotKeepTheLinkThere(String extension, String content, boolean isSent) {
        settings.getProgress().getExactToMoon().setEpub(isSent);
        settings.getHighlights().setToMoon(isSent);
        saveSettings();
        synced(PLACE);
        store.write(OLD + extension, content.getBytes(UTF_8));
        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, SOON);
        download();

        sync();
        sync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    @Test
    void aDryRunRenamesNothing() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(OLD + ".po");
    }

    /** An earlier download, by the title of then. Of several since that nobody opened, too. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void theOlderCopyIsKnownByItsNameWhateverTheBookIsCalledNow(int downloads) {
        synced(PLACE, DOWNLOADED);
        for (String title : List.of("Odysseus", "Ulixes").subList(0, downloads)) {
            setTitle(title);
            downloadAndSync();
            assertThat(linkedTo()).containsExactly(title + " -.epub");
        }
        downloadWasDaysAgo();
        moonIsAt(DOWNLOADED, EVEN_LATER, 35.7, LATER_ON);
        folderListing.forget();

        syncAll();
        syncAll();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
    }

    /** It has the same title, and was started under that name by an older version. The phone has this one now. */
    @Test
    void aBookThatHadTheNameUntilTheDownloadLosesIt() {
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        moonIsAt(DOWNLOADED, FAR_BACK, 6, YESTERDAY);
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, fileOf(other), MOON_USER_AGENT));
        synced(PLACE);
        assertThat(controller.getBookLinks(other)).extracting(MoonBookLink::moonFileName).containsExactly(DOWNLOADED);

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(controller.getBookLinks(other)).extracting(MoonBookLink::moonFileName).containsExactly((String) null);
        assertThat(controller.getBookChoices(bookId).skipped()).as("the place there was read in the other one, or in this one: nobody knows").hasSize(1);
    }

    /** The name is that other book's by right, whatever the title of this one is. */
    @Test
    void theExactNameOfAnotherBooksFileIsNotTaken() {
        transactionTemplate.executeWithoutResult(_ -> persistTwin(DOWNLOADED, "Another"));
        synced(PLACE);

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(OLD + ".po");
    }

    // ---- The highlights ----

    @Test
    void theHighlightFileGetsTheNameToo() throws IOException {
        synced(PLACE);
        moonHas(NOW, highlight(NAVY), bookmark("a bookmark"));
        pull();
        assertThat(only().getText()).isEqualTo(NAVY);

        downloadAndSync();

        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        MoonAnnotationFile renamed = notesOf(DOWNLOADED);
        assertThat(renamed.records()).extracting(MoonAnnotationRecord::text, MoonAnnotationRecord::bookmark).containsExactly(tuple(NAVY, ""), tuple("", "a bookmark"));
        assertThat(renamed.header().orElseThrow().totalLength()).as("or Moon+ wouldn't take it").isEqualTo(String.valueOf(Files.size(file)));
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(sync()).as("both sides are still in step").isEmpty();
        assertThat(only().getText()).isEqualTo(NAVY);
    }

    /** The download comes before the sync that a highlight plans. */
    @Test
    void whatWasHighlightedJustNowIsThereRightAfterTheDownload() {
        settings.getProgress().setStartInMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        readOnTo(LATER);
        assertThat(names()).containsExactly(OLD + ".po");
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        downloadAndSync();

        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        assertThat(notesOf(DOWNLOADED).records()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(store.spareFiles).isEqualTo(98);
    }

    /** Only its highlight file was there, as from before the position was sent, too. */
    @Test
    void thePositionIsMadeWithTheRenamedHighlightFile() {
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        assertThat(names()).containsExactly(OLD + ".an");
        settings.getProgress().setStartInMoon(true);
        settings.getProgress().setStartOnDownloadOnly(true);
        saveSettings();
        readOnTo(LATER);

        downloadAndSync();

        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        assertThat(position(DOWNLOADED).serialize()).contains("*" + LATER + ":");
    }

    /** They are at the places of notes that the new copy doesn't have, or of others that it is to get. */
    @Test
    void recordsOfDeletedNotesStayBehind() {
        synced(PLACE);
        moonHas(NOW, highlight(NAVY), deleted(highlight(CITIZEN)));

        downloadAndSync();

        assertThat(notesOf(DOWNLOADED).records()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
    }

    /** Moon+ was faster than Grimmory: its own file only has what was made in the new copy. */
    @Test
    void whatTheNewCopyHasNotSeenIsNotTakenForDeleted() {
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        synced(PLACE);
        moonHas(NOW, highlight(NAVY));
        pull();
        downloadAndSync();
        assertThat(known()).extracting(MoonHighlightEntity::getSent).containsExactly(MoonSentHighlight.NEW);

        moonHas(DOWNLOADED, SOON, highlight(BLOODY));
        sync();

        assertThat(annotations()).extracting(one -> one.getText()).containsExactlyInAnyOrder(NAVY, BLOODY);
        assertThat(notesOf(DOWNLOADED).highlights()).extracting(MoonAnnotationRecord::text).containsExactlyInAnyOrder(NAVY, BLOODY);
    }

    @Test
    void onceTheNewCopyHasThemADeletionThereCounts() {
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        synced(PLACE);
        moonHas(NOW, highlight(NAVY), highlight(CITIZEN));
        pull();
        downloadAndSync();
        moonHas(DOWNLOADED, SOON, highlight(NAVY), highlight(CITIZEN));
        sync();

        moonHas(DOWNLOADED, LATER_ON, highlight(CITIZEN));
        sync();

        assertThat(only().getText()).isEqualTo(CITIZEN);
    }

    /** Not made by Grimmory from a spare file, so it isn't its own to write over. */
    @Test
    void whenHighlightsAreNotSentTheirFileKeepsItsName() {
        settings.getHighlights().setToMoon(false);
        settings.getHighlights().setDeleteInGrimmory(true);
        saveSettings();
        synced(PLACE);
        moonHas(NOW, highlight(NAVY));
        pull();

        downloadAndSync();
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", OLD + ".an");
        moonHas(DOWNLOADED, SOON, highlight(BLOODY));
        pull();

        assertThat(annotations()).extracting(one -> one.getText()).containsExactlyInAnyOrder(NAVY, BLOODY);
    }

    /** Another edition, with the same title: Grimmory made its highlight file when Moon+ had downloaded that one. */
    @Test
    void theHighlightsOfAnotherBookThatHadTheNameDoNotComeAlong() {
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, fileOf(other), MOON_USER_AGENT));
        synced(PLACE);
        moonHas(DOWNLOADED, NOW, highlight(CITIZEN));
        madeBefore(DOWNLOADED + ".an", other);

        downloadAndSync();
        sync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(annotations()).isEmpty();
        assertThat(notesOf(DOWNLOADED).records()).as("the phone has this book under that name now").isEmpty();
    }

    /** Nobody has read in this one yet: it only has a highlight. */
    @Test
    void thePlaceInAnotherBookThatHadTheNameDoesNotComeAlong() {
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, fileOf(other), MOON_USER_AGENT));
        moonHas(OLD, NOW, highlight(NAVY));
        link();
        pull();
        moonIsAt(DOWNLOADED, FURTHEST, 60, SOON);
        madeBefore(DOWNLOADED + ".po", other);

        downloadAndSync();
        sync();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(position(DOWNLOADED).serialize()).as("the phone has this book under that name now").contains("*" + START + ":");
        assertThat(progress().getProgressPercent()).isZero();
        assertThat(only().getText()).isEqualTo(NAVY);
    }

    /** What Grimmory makes for the older copy then is the very same highlight file that the download has. */
    @Test
    void theLinkDoesNotGoBackToADownloadForItsHighlightFile() {
        settings.getProgress().setStartInMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        readOnTo(LATER);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        downloadAndSync();
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        downloadWasDaysAgo();
        moonIsAt(OLD, FURTHEST, 60, TOMORROW);

        for (int run = 0; run < 4; run++) {
            renaming.forgetFailures(bookFileId);
            syncAll();
            assertThat(linkedTo()).containsExactly(OLD);
        }

        assertThat(entriesAboutTheLink()).as("only of the download").hasSize(1);
    }

    /** Whoever wrote the file: it is the same that the next sync finds under its new name. */
    @ParameterizedTest
    @ValueSource(strings = {"sync now", "sync all"})
    void whenTheAnswerAboutMoonsHighlightFileGetsLostWhatIsToBeChosenStaysThat(String how) {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(FURTHEST, 60, SOON);
        moonHas(SOON, highlight(NAVY));
        link();
        pull();
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
        loseTheAnswerToRenaming(".an");
        downloadAndSync();
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");

        factory().store = store;
        folderListing.forget();
        syncBy(how);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(position(DOWNLOADED).serialize()).contains("*" + FURTHEST + ":");
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
        assertThat(only().getText()).isEqualTo(NAVY);
    }

    @Test
    void whenOnlyThePositionCouldBeRenamedTheHighlightFileFollows() {
        settings.getProgress().setStartInMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        synced(PLACE);
        moonHas(NOW, highlight(NAVY));
        pull();
        whenFirstRenaming(".an", _ -> {
            throw new MoonStoreException(Problem.UNREACHABLE, "The test asked for it");
        });
        downloadAndSync();
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", OLD + ".an");
        factory().store = store;
        folderListing.forget();
        downloadWasDaysAgo();

        syncAll();

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(only().getText()).isEqualTo(NAVY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sync now", "sync all"})
    void whenMoonWritesThePositionRightBeforeItIsRenamedTheNextSyncGoesOn(String how) {
        settings.getProgress().setStartInMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
        synced(PLACE);
        moonHas(NOW, highlight(NAVY));
        pull();
        moonWritesBeforeRenaming(EVEN_LATER);

        downloadAndSync();
        assertThat(names()).containsExactlyInAnyOrder(OLD + ".po", DOWNLOADED + ".an");
        factory().store = store;
        folderListing.forget();
        syncBy(how);

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        assertThat(store.spareFiles).isEqualTo(100);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(only().getText()).isEqualTo(NAVY);
    }

    // ---- Steps ----

    private void synced(String place, String moonFileName) {
        moonIsAt(moonFileName, place, 33.8, NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    private void syncBy(String how) {
        switch (how) {
            case "the download" -> runPlanned(Duration.ZERO);
            case "the page" -> pull();
            case "sync now" -> sync();
            case "sync all" -> syncAll();
            case "reading" -> readOnTo(LATER);
            default -> throw new IllegalArgumentException(how);
        }
    }

    private void downloadWasDaysAgo() {
        downloadWasAt(Instant.now().minus(Duration.ofDays(2)));
    }

    private void downloadWasAt(@Nullable Instant at) {
        transactionTemplate.executeWithoutResult(_ -> em.createQuery("UPDATE MoonDownloadEntity d SET d.downloadedAt = :at").setParameter("at", at).executeUpdate());
    }

    private long fileOf(long book) {
        return transactionTemplate.execute(_ -> em.createQuery("SELECT f.id FROM BookFileEntity f WHERE f.book.id = :id", Long.class).setParameter("id", book).getSingleResult());
    }

    /** By Grimmory, for another book. */
    private void madeBefore(String name, long book) {
        MoonMadeFileEntity made = new MoonMadeFileEntity();
        made.setUserId(userId);
        made.setBookId(book);
        made.setBookFileId(fileOf(book));
        made.setMoonFileName(name);
        made.setMd5(store.find(name).orElseThrow().md5());
        transactionTemplate.executeWithoutResult(_ -> em.persist(made));
    }

    private List<String> names() {
        return store.list().stream().map(MoonFile::name).toList();
    }

    private MoonPosition position(String moonFileName) {
        return MoonPosition.parse(new String(store.read(moonFileName + ".po").orElseThrow(), UTF_8));
    }

    private MoonAnnotationFile notesOf(String moonFileName) {
        return MoonAnnotationFile.parse(store.read(moonFileName + ".an").orElseThrow());
    }

    private List<Tuple> entriesAboutTheLink() {
        return controller.getBookHistory(bookId, null).entries().stream().filter(entry -> entry.kind() == MoonSyncKind.LINK)
                .map(entry -> tuple(entry.direction(), entry.result(), entry.moonFileName())).toList();
    }

    private List<Tuple> failures() {
        return controller.getBookHistory(bookId, null).entries().stream().filter(entry -> entry.result() == MoonSyncResult.FAILED)
                .map(entry -> tuple(entry.direction(), entry.problem(), entry.moonFileName())).toList();
    }

    /** To the first time, though the file is renamed all the same. */
    private void loseTheAnswerToRenaming(String extension) {
        whenFirstRenaming(extension, renaming -> {
            renaming.get();
            throw new MoonStoreException(Problem.UNREACHABLE, "The test asked for it");
        });
    }

    /** In the older copy, so that the position can't be renamed as it was. */
    private void moonWritesBeforeRenaming(String place) {
        whenFirstRenaming(".po", renaming -> {
            moonIsAt(OLD, place, 35.7, SOON);
            return renaming.get();
        });
    }

    private void whenFirstRenaming(String extension, Function<Supplier<Optional<MoonFile>>, Optional<MoonFile>> how) {
        AtomicBoolean isDone = new AtomicBoolean();
        MoonStore wrapped = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            Supplier<Optional<MoonFile>> renaming = () -> store.renameIfUnchanged(call.getArgument(0), call.getArgument(1), call.getArgument(2));
            boolean isFirst = call.<String>getArgument(1).endsWith(extension) && !isDone.getAndSet(true);
            return isFirst ? how.apply(renaming) : renaming.get();
        }).when(wrapped).renameIfUnchanged(any(), any(), any());
        factory().store = wrapped;
    }
}
