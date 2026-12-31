package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkOverview.UnlinkedMoonBook;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.MoonSentHighlight;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncKind;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.entity.MoonHighlightEntity;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private static final String BLOODY = "the bloody";
    private static final String PHONE = "1738611943423";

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

    /** Moon+ was faster than Grimmory, and has written the start of the book over the place. */
    @Test
    void aDownloadThatIsOpenedBeforeTheFileIsThereDoesNotLoseThePlace() {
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

    /** As when Google couldn't be reached right after the download. */
    @ParameterizedTest
    @ValueSource(strings = {"the page", "sync now", "sync all", "reading"})
    void whatTheDownloadCouldNotDoIsDoneLater(String how) {
        synced(PLACE);
        download();
        assertThat(linkedTo()).containsExactly(OLD);

        switch (how) {
            case "the page" -> pull();
            case "sync now" -> sync();
            case "sync all" -> syncAll();
            default -> readOnTo(LATER);
        }

        assertThat(linkedTo()).containsExactly(DOWNLOADED);
        assertThat(names()).containsExactly(DOWNLOADED + ".po");
    }

    @Test
    void whenTheAnswerGetsLostTheNextSyncKnowsTheFile() {
        synced(PLACE);
        loseTheAnswerToRenaming();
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

    @Test
    void aDryRunRenamesNothing() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();

        downloadAndSync();

        assertThat(linkedTo()).containsExactly(OLD);
        assertThat(names()).containsExactly(OLD + ".po");
    }

    /** It has the same title, and was started under that name by an older version. The phone has this one now. */
    @Test
    void aBookThatHadTheNameUntilTheDownloadLosesIt() {
        long other = transactionTemplate.execute(_ -> persistTwin("Other.epub", "Ulysses"));
        moonIsAt(DOWNLOADED, FAR_BACK, 6, YESTERDAY);
        long otherFile = transactionTemplate.execute(_ -> em.createQuery("SELECT f.id FROM BookFileEntity f WHERE f.book.id = :id", Long.class)
                .setParameter("id", other).getSingleResult());
        eventPublisher.publishEvent(new OpdsDownloadEvent(userId, otherFile, MOON_USER_AGENT));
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

    // ---- Steps ----

    private void downloadAndSync() {
        download();
        runPlanned(Duration.ZERO);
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

    /** Of the first file, which is renamed all the same. */
    private void loseTheAnswerToRenaming() {
        AtomicBoolean isLost = new AtomicBoolean();
        MoonStore losing = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            Object renamed = store.renameIfUnchanged(call.getArgument(0), call.getArgument(1), call.getArgument(2));
            if (!isLost.getAndSet(true)) {
                throw new MoonStoreException(Problem.UNREACHABLE, "The test asked for it");
            }
            return renamed;
        }).when(losing).renameIfUnchanged(any(), any(), any());
        factory().store = losing;
    }
}
