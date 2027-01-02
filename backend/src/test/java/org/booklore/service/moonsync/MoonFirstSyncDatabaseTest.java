package org.booklore.service.moonsync;

import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/** The first time that a book is synced, and each side has a place of its own: neither knew the other's, so nothing is taken over or sent before someone chose. */
@DatabaseTest
class MoonFirstSyncDatabaseTest extends MoonSyncDatabaseTest {

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
        planSyncs();
    }

    @ParameterizedTest
    @CsvSource({CHAPTER_START + ", 31, true", CHAPTER_START + ", 31, false", EVEN_LATER + ", 35.7, true", EVEN_LATER + ", 35.7, false"})
    void whichPlaceToKeepIsAskedWhicheverIsFurtherOnOrNewer(String place, double percent, boolean moonIsNewer) {
        grimmoryIsAt(cfi(LATER), percent(LATER), NOW);
        moonIsAt(place, percent, moonIsNewer ? SOON : YESTERDAY);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APART);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(placeInMoon()).isEqualTo(place);
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
        assertThat(sync()).as("still nobody chose").isEmpty();
        assertThat(placeInMoon()).isEqualTo(place);
    }

    @Test
    void grimmorysPlaceCanBeKept() {
        apart();

        controller.keepGrimmory(bookId, controller.getBookChoices(bookId).skipped().getFirst().id());

        assertThat(placeInMoon()).isEqualTo(LATER);
        moonIsAt("18@0#0", 60, TOMORROW);
        assertThat(pullOne().result()).as("both know each other now").isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Moon+ never gets to know it then, so reading on there would ask each time. */
    @Test
    void grimmorysPlaceIsOnlyChosenOnceWhereItIsNotSent() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        apart();

        controller.keepGrimmory(bookId, controller.getBookChoices(bookId).skipped().getFirst().id());

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        moonIsAt("18@0#0", 60, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void readingOnHereChoosesTooWhereItIsNotSent() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        planSyncs();
        apart();

        readOnTo(CHAPTER_START);
        pull();
        assertThat(controller.getBookChoices(bookId).skipped()).isEmpty();

        moonIsAt("18@0#0", 60, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void moonsPlaceCanBeUsed() {
        apart();

        controller.useMoon(bookId, controller.getBookChoices(bookId).skipped().getFirst().id());

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    /** They read on there without having been asked. */
    @Test
    void itIsStillAskedWhenMoonMovesOnBeforeSomeoneChose() {
        apart();
        moonIsAt("18@0#0", 60, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APART);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
    }

    /** The phone opened it at the start, as it didn't know Grimmory's place. */
    @ParameterizedTest
    @CsvSource({FAR_BACK + ", 6", "18@0#0, 60"})
    void itIsStillAskedWhenMoonReadsOnFromTheStart(String place, double percent) {
        grimmoryIsAt(cfi(LATER), percent(LATER), NOW);
        moonIsAt(START, 0, SOON);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        moonIsAt(place, percent, TOMORROW);
        assertThat(pull()).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
    }

    /** The first sync kept Grimmory's place, but Moon+ hasn't got it. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aPlaceThatWasKeptButNotSentIsAskedAboutWhenMoonReadsOn(boolean isSentLater) {
        settings.getProgress().getExactToMoon().setEpub(isSentLater);
        saveSettings();
        moonIsAt(START, 0, YESTERDAY);
        grimmoryIsAt(cfi(LATER), percent(LATER), NOW);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.GRIMMORY_NEWER);

        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pull()).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(controller.getBookChoices(bookId).skipped()).hasSize(1);
    }

    @Test
    void theReaderAsks() {
        apart();

        assertThat(controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi(LATER), null, percent(LATER), false)))
                .hasValueSatisfying(asked -> assertThat(asked.skipped()).isEqualTo(MoonSyncResult.APART));
    }

    /** Near each other, the newer one counts, as in any sync. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void placesNearEachOtherAreNotAskedAbout(boolean moonIsNewer) {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), NOW);
        moonIsAt(LATER, percent(LATER), moonIsNewer ? SOON : YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(moonIsNewer ? MoonSyncResult.APPLIED : MoonSyncResult.GRIMMORY_NEWER);
    }

    @Test
    void aBookThatNobodyReadHereTakesMoonsPlace() {
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** The reader saves the start of a book when it opens it. */
    @Test
    void aBookThatIsAtItsStartHereDoesToo() {
        grimmoryIsAt(cfi(START), 0, NOW);
        moonIsAt(PLACE, 33.8, YESTERDAY);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
    }

    /** Where Moon+ opens any book that it doesn't know. */
    @Test
    void theStartOfTheBookInMoonIsNoPlaceToKeep() {
        moonIsAt(START, 0, YESTERDAY);
        grimmoryIsAt(cfi(LATER), percent(LATER), NOW);
        link();

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.GRIMMORY_NEWER, MoonSyncResult.APPLIED);

        assertThat(placeInMoon()).isEqualTo(LATER);
    }

    // ---- Steps ----

    /** Moon+ is further on, and newer. */
    private void apart() {
        grimmoryIsAt(cfi(LATER), percent(LATER), NOW);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        link();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APART);
    }

    private String placeInMoon() {
        String position = new String(store.read("Ulysses.epub.po").orElseThrow(), UTF_8);
        return position.substring(position.indexOf('*') + 1, position.indexOf(':'));
    }
}
