package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonBookLink;
import org.booklore.model.dto.moonsync.MoonLinkState;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.position.format.MoonAnnotationFile;
import org.booklore.service.moonsync.position.format.MoonAnnotationRecord;
import org.booklore.service.moonsync.store.MoonFile;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Books are only started in Moon+ once it downloads them: until then nothing is made in its folder, and no spare file is used. */
@DatabaseTest
class MoonStartOnDownloadDatabaseTest extends HighlightSyncDatabaseTest {

    private static final String OWN = "Ulysses.epub";
    /** Moon+'s name for a download of the book, which has no author. */
    private static final String DOWNLOADED = "Ulysses -.epub";

    @BeforeEach
    void startOnDownload() {
        settings.getProgress().setEnabled(true);
        settings.getProgress().getExactToMoon().setEpub(true);
        settings.getProgress().setStartInMoon(true);
        settings.getProgress().setStartOnDownloadOnly(true);
        saveSettings();
        planSyncs();
    }

    @Test
    void readingOnMakesNothingWhateverSyncsTheBook() {
        readOnTo(LATER);
        assertNothingIsMade();

        sync();
        syncAll();
        pull();
        readOnTo(EVEN_LATER);

        assertNothingIsMade();
        assertThat(warnings()).isEmpty();
    }

    @Test
    void thePageSaysThatItWaits() {
        readOnTo(LATER);

        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state).containsExactly(MoonLinkState.WAITING_FOR_DOWNLOAD);
    }

    @Test
    void theDownloadMakesOneFileWithThePlaceOfThen() {
        readOnTo(LATER);
        readOnTo(EVEN_LATER);

        downloadAndSync();

        assertThat(store.list()).extracting(MoonFile::name).containsExactly(DOWNLOADED + ".po");
        assertThat(store.spareFiles).isEqualTo(99);
        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(EVEN_LATER);
        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state, MoonBookLink::moonFileName).containsExactly(tuple(MoonLinkState.LINKED, DOWNLOADED));
    }

    @Test
    void aBookThatWasDownloadedBeforeIsStartedAtOnce() {
        download();

        readOnTo(LATER);

        assertThat(placeInMoon(DOWNLOADED)).isEqualTo(LATER);
        assertThat(store.spareFiles).isEqualTo(99);
    }

    @Test
    void theDownloadOfABookThatWasOnlyOpenedMakesNothing() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        readPage(userId, bookFileId, cfi(PLACE), percent(PLACE));
        runPlanned(MoonReadingListener.AFTER_LAST_PAGE);

        downloadAndSync();

        assertNothingIsMade();
    }

    /** Copied to the phone by hand, or long ago. */
    @Test
    void aCopyOnThePhoneIsLinkedOnceMoonHasReadItAndAskedAbout() {
        readOnTo(LATER);
        moonIsAt(OWN, EVEN_LATER, 35.7, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APART);

        assertThat(controller.getBookLinks(bookId)).extracting(MoonBookLink::state, MoonBookLink::moonFileName).containsExactly(tuple(MoonLinkState.LINKED, OWN));
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(store.spareFiles).isEqualTo(100);
    }

    @Test
    void onceItIsTurnedOffTheBookIsStarted() {
        readOnTo(LATER);
        settings.getProgress().setStartOnDownloadOnly(false);
        saveSettings();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);

        assertThat(placeInMoon(OWN)).isEqualTo(LATER);
    }

    // ---- Highlights ----

    @Test
    void highlightsWaitForTheDownloadToo() {
        makeHighlightFiles();
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);
        runPlanned(MoonReadingListener.AFTER_LAST_HIGHLIGHT);
        readOnTo(LATER);
        sync();
        assertNothingIsMade();
        assertThat(warnings()).as("nobody has to do anything about it").isEmpty();

        downloadAndSync();

        assertThat(store.list()).extracting(MoonFile::name).containsExactlyInAnyOrder(DOWNLOADED + ".po", DOWNLOADED + ".an");
        assertThat(MoonAnnotationFile.parse(store.read(DOWNLOADED + ".an").orElseThrow()).highlights()).extracting(MoonAnnotationRecord::text).containsExactly(NAVY);
        assertThat(store.spareFiles).isEqualTo(98);
    }

    /** It wrote the position, so the phone has the book under that name. */
    @Test
    void aBookThatMoonHasReadGetsItsHighlightFile() {
        makeHighlightFiles();
        synced(PLACE);
        highlightHere(cfiOf(NAVY), NAVY, "#FACC15", null, NOW);

        sync();

        assertThat(store.find(OWN + ".an")).isPresent();
    }

    // ---- Steps ----

    private void makeHighlightFiles() {
        settings.getHighlights().setToMoon(true);
        settings.getHighlights().setCreateMoonFiles(true);
        saveSettings();
    }

    private void downloadAndSync() {
        download();
        runPlanned(Duration.ZERO);
    }

    private void assertNothingIsMade() {
        assertThat(store.list()).isEmpty();
        assertThat(store.spareFiles).isEqualTo(100);
    }

    private String placeInMoon(String moonFileName) {
        String position = new String(store.read(moonFileName + ".po").orElseThrow(), UTF_8);
        return position.substring(position.indexOf('*') + 1, position.indexOf(':'));
    }
}
