package org.booklore.service.moonsync;

import org.booklore.exception.APIException;
import org.booklore.model.dto.moonsync.MoonReaderOpening;
import org.booklore.model.dto.moonsync.MoonReaderPlace;
import org.booklore.model.dto.moonsync.MoonReaderSync;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonStore;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/** What Grimmory's reader learns of Moon+'s position when it opens a book, and what someone chooses there. */
@DatabaseTest
class MoonReaderDatabaseTest extends MoonSyncDatabaseTest {

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
    }

    // ---- When it asks ----

    @Test
    void asksBeforeItTakesOverAPlaceFurtherAway() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.moonPlace()).isEqualTo(EVEN_LATER);
            assertThat(place.cfi()).isEqualTo(cfi(EVEN_LATER));
            assertThat(place.percent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
            assertThat(place.chapter()).isNotBlank();
            assertThat(place.readAt()).isCloseTo(SOON, within(1, ChronoUnit.SECONDS));
            assertThat(place.skipped()).isNull();
            assertThat(place.sentToMoon()).isTrue();
            assertThat(place.dryRun()).isFalse();
        });
    }

    /** Someone can close the reader without an answer. */
    @Test
    void changesNothingUntilItIsAnswered() {
        synced(PLACE);
        long entries = historyRepository.count();
        moonIsAt(EVEN_LATER, 35.7, SOON);

        assertThat(open()).isPresent();
        assertThat(open()).as("asks again").isPresent();

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(historyRepository.count()).isEqualTo(entries);
        assertThat(pullOne().result()).as("still news for the book's page").isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void opensAPlaceNearbyWithoutAsking() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isFalse();
            assertThat(place.cfi()).isEqualTo(cfi(LATER));
        });

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(open()).isEmpty();
    }

    @Test
    void saysNothingWhenMoonIsOnThePageThatOpens() {
        String page = page(PLACE, LATER);
        grimmoryIsAt(page, percent(LATER), YESTERDAY);
        moonIsAt("15@0#26000", 33.8, NOW);
        link();

        assertThat(open()).isEmpty();

        assertThat(progress().getPositionData()).isEqualTo(page);
    }

    /** Moon+ gives the start of the line above for a place in it. */
    @Test
    void doesNotAskAboutAnOldPlaceInTheLineThatThePageStartsWith() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();
        grimmoryIsAt(cfi("15@0#24990"), percent("15@0#24990"), SOON.plusSeconds(60));
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(open()).isEmpty();
    }

    /** In landscape that line can start far before the page. */
    @ParameterizedTest
    @CsvSource({"200, false", "201, true"})
    void asksAboutAnOldPlaceBeforeTheLineThatThePageStartsWith(int before, boolean asks) {
        moonIsAt("15@0#" + (35533 - before), 33.8, NOW);
        link();
        pullOne();
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();
        grimmoryIsAt(cfi(LATER), percent(LATER), SOON.plusSeconds(60));
        moonIsAt("15@0#" + (35533 - before), 33.8, LATER_ON);

        assertThat(open().isPresent()).isEqualTo(asks);
    }

    @Test
    void saysNothingWhenNothingChanged() {
        synced(PLACE);

        assertThat(open()).isEmpty();
        assertThat(store.read("Ulysses.epub.po")).isPresent();
    }

    /** The newest place wins on the book's page, but here someone can say which one they mean. */
    @Test
    void asksAlsoWhenGrimmorysPlaceIsNewer() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), LATER_ON);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.skipped()).isNull();
        });
    }

    @Test
    void asksForABookThatWasNotReadHere() {
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(openAt(null, null)).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).as("there is nothing to send").isFalse();
            assertThat(place.pagesSentToMoon()).as("until someone turns a page").isTrue();
        });
        assertThat(stay(PLACE)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT);
        grimmoryIsAt(cfi(START), 0, SOON);
        assertThat(sync()).as("only opened").isEmpty();
        assertThat(placeInMoon()).isEqualTo(PLACE);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), LATER_ON);
        sync();
        assertThat(placeInMoon()).as("read on").isEqualTo(FAR_BACK);
    }

    @Test
    void asksAboutThePlaceThatWasLeftAlone() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.moonPlace()).isEqualTo(START);
            assertThat(place.skipped()).isEqualTo(MoonSyncResult.BACKWARDS);
        });
    }

    @Test
    void saysWhyAPlaceWouldBeLeftAlone() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(open()).hasValueSatisfying(place -> assertThat(place.skipped()).isEqualTo(MoonSyncResult.STALE));
    }

    /** The place that was left alone can be close by, but the page still asks about it. */
    @Test
    void asksAboutAPlaceLeftAloneNearbyToo() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.skipped()).isEqualTo(MoonSyncResult.STALE);
        });
    }

    // ---- The book's page was there first ----

    @Test
    void asksAReaderThatDoesNotKnowYetWhatThePageTookOver() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();

        assertThat(openAt(cfi(PLACE), percent(PLACE))).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.moonPlace()).isEqualTo(EVEN_LATER);
        });
        assertThat(jump(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).doesNotContain(MoonSyncResult.FAILED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void sendsAReaderToAPlaceNearbyThatThePageTookOver() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();

        assertThat(openAt(cfi(PLACE), percent(PLACE))).hasValueSatisfying(place -> {
            assertThat(place.ask()).isFalse();
            assertThat(place.cfi()).isEqualTo(cfi(LATER));
        });
    }

    @Test
    void asksWhenAReaderSavedItsOldPlaceOverWhatThePageTookOver() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), LATER_ON);

        assertThat(open()).hasValueSatisfying(place -> assertThat(place.ask()).isTrue());
        jump(EVEN_LATER);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    /** Whether the reader saves its place again or not: it doesn't when it is open already, or saved the same one last. */
    @Test
    void stayGoesBackFromWhatThePageTookOver() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        pullOne();
        assertThat(openAt(cfi(PLACE), percent(PLACE))).isPresent();

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.UNDONE), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(PLACE);
        grimmoryIsAt(cfi(PLACE), percent(PLACE), LATER_ON);
        assertThat(sync()).isEmpty();
        assertThat(open()).isEmpty();
    }

    /** The question was open in one tab, and the book's page in another. */
    @Test
    void stayGoesBackAlsoWhenThePageTookItOverAfterItWasAsked() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        pullOne();
        factory().failure = Problem.UNREACHABLE;

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.FAILED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        factory().failure = null;
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    /** The reader opens every file of a book where the one read last was, so it knew that place before the page's sync. */
    @Test
    void stayAtThePlaceOfAnotherFileSendsNothingAfterThePageTookThisOneOver() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), "epubcfi(/6/8!/4/2)", 80, YESTERDAY.plusSeconds(60));
        moonIsAt(PLACE, 33.8, NOW);
        link();
        pullOne();
        assertThat(openAt("epubcfi(/6/8!/4/2)", 80f)).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).isFalse();
        });

        assertThat(stay(PLACE)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE);

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
        assertThat(sync()).as("nor later").isEmpty();
    }

    /** As above, but Moon+'s place is older than that of the other file, which the page keeps showing then. */
    @Test
    void stayAtThePlaceOfAnotherFileReadSinceSendsNothingEither() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), "epubcfi(/6/8!/4/2)", 80, SOON);
        link();
        assertThat(openAt("epubcfi(/6/8!/4/2)", 80f)).hasValueSatisfying(place -> assertThat(place.sentToMoon()).isFalse());
        pullOne();

        assertThat(stay(PLACE)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE);

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(sync()).as("nor later").isEmpty();
    }

    /** The book has the percentage of the audiobook then, but the reader opens where the e-book was read. */
    @Test
    void anAudiobookReadLastDoesNotCountAsTheReadersPlace() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        grimmoryIsAt(addAnotherFile(BookFileType.AUDIOBOOK), "3600", 60, YESTERDAY.plusSeconds(60));
        moonIsAt(EVEN_LATER, 35.7, NOW);
        link();
        pullOne();
        assertThat(openAt(cfi(PLACE), 60f)).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).isTrue();
            assertThat(place.grimmoryPercent()).isCloseTo(percent(PLACE), within(0.06f));
        });

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE, MoonSyncResult.APPLIED);

        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    @Test
    void doesNotAskAgainBecauseAnAudiobookWasHeardOn() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        long audiobook = addAnotherFile(BookFileType.AUDIOBOOK);
        grimmoryIsAt(audiobook, "3600", 60, YESTERDAY.plusSeconds(60));
        moonIsAt(PLACE, 33.8, NOW);
        link();
        pullOne();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), SOON);
        grimmoryIsAt(audiobook, "3660", 61, LATER_ON);

        assertThat(openAt(cfi(EVEN_LATER), 61f)).isEmpty();
    }

    /** The reader saved the page it opened, or turned to, before Moon+'s place was found. */
    @Test
    void saysThatStayIsSentAlsoWhenTheReaderHasSavedAPageSince() {
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        grimmoryIsAt(page(LATER, EVEN_LATER), percent(EVEN_LATER), SOON);

        assertThat(openAt(cfi(LATER), percent(LATER))).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).isTrue();
        });
        assertThat(stay(FAR_BACK)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT, MoonSyncResult.APPLIED);
    }

    /** From a Kobo, say: Moon+ gets the place once the reader has found the page. */
    @Test
    void promisesToSendNothingWhenOnlyThePercentageIsKnown() {
        grimmoryIsAt(null, 10, YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();

        assertThat(openAt(null, 10f)).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).isFalse();
        });
    }

    @Test
    void stayMakesABookUnreadAgainThatThePageTookOver() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        pullOne();
        assertThat(openAt(null, null)).hasValueSatisfying(place -> assertThat(place.sentToMoon()).isFalse());

        assertThat(stay(PLACE)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE);

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(pull()).isEmpty();
    }

    /** The page only knew the percentage. */
    @Test
    void givesTheReaderTheExactPlaceThatWasMissing() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.ask()).isFalse();
            assertThat(place.cfi()).isEqualTo(cfi(PLACE));
        });
        assertThat(open()).isEmpty();
    }

    // ---- The reader was open all along ----

    /** It saved the page with Moon+'s place, and someone went back on the book's page then. */
    @Test
    void sendsAReaderThatIsStillAtAnUndonePlaceBack() {
        String page = undonePage();

        assertThat(stillOpenAt(page, percent(EVEN_LATER))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isTrue();
            assertThat(place.ask()).isFalse();
            assertThat(place.cfi()).isEqualTo(cfi(PLACE));
            assertThat(place.percent()).isCloseTo(percent(PLACE), within(0.06f));
        });
        assertThat(open()).as("one that knows").isEmpty();
    }

    @Test
    void sendsAReaderAtAnUndonePlaceToWhereSomeoneReadOnSince() {
        String page = undonePage();
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);

        assertThat(stillOpenAt(page, percent(EVEN_LATER))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isTrue();
            assertThat(place.cfi()).isEqualTo(cfi(LATER));
        });
    }

    @Test
    void sendsAReaderBackFromAnUndonePlaceAlsoWhenDriveCannotBeReached() {
        String page = undonePage();
        factory().failure = Problem.UNREACHABLE;

        assertThat(stillOpenAt(page, percent(EVEN_LATER))).hasValueSatisfying(place -> assertThat(place.undone()).isTrue());
    }

    @Test
    void leavesAReaderAloneThatReadOnToTheUndonePlace() {
        String page = undonePage();
        grimmoryIsAt(page, percent(EVEN_LATER), LATER_ON);

        assertThat(stillOpenAt(page, percent(EVEN_LATER))).isEmpty();
    }

    @Test
    void asksAReaderThatReadOnToTheUndonePlaceBeforeMoonWentOn() {
        String page = undonePage();
        grimmoryIsAt(page, percent(EVEN_LATER), LATER_ON);
        sync();
        moonIsAt(FAR_BACK, 9, LATER_ON.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(stillOpenAt(page, percent(EVEN_LATER))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isFalse();
            assertThat(place.ask()).isTrue();
        });
    }

    @Test
    void sendsAReaderAtAnUndonePlaceToTheStartOfABookThatIsUnreadAgain() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        long takenOver = pullOne().id();
        controller.undo(bookId, takenOver);

        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isTrue();
            assertThat(place.cfi()).isNull();
            assertThat(place.percent()).isZero();
        });
    }

    /** One of two tabs, and the phone went on from where the other one was. */
    @Test
    void asksAReaderThatWasOpenWhileSomeoneReadOnInAnotherOne() {
        synced(FAR_BACK);
        grimmoryIsAt(cfi(PLACE), percent(PLACE), SOON);
        sync();
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(stillOpenAt(cfi(FAR_BACK), percent(FAR_BACK))).as("before the phone went on").hasValueSatisfying(place -> assertThat(place.moonPlace()).isEqualTo(PLACE));
        moonIsAt(EVEN_LATER, 35.7, LATER_ON);
        pullOne();

        assertThat(stillOpenAt(cfi(FAR_BACK), percent(FAR_BACK))).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.moonPlace()).isEqualTo(EVEN_LATER);
        });
        jump(EVEN_LATER);
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    /** Moon+'s place is older then, and the reader that stayed open would save it over the newer one. */
    @ParameterizedTest
    @ValueSource(strings = {LATER, EVEN_LATER})
    void sendsNoReaderThatStayedOpenToAPlaceFromWhereSomeoneReadOnInAnotherOne(String takenOver) {
        synced(PLACE);
        moonIsAt(takenOver, percent(takenOver), SOON);
        pullOne();
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), LATER_ON);

        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).isEmpty();

        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
    }

    /** All e-book files of a book open where the one read last was. */
    @Test
    void sendsAReaderBackFromAnUndonePlaceToThatOfAnotherFile() {
        String inOther = "epubcfi(/6/8!/4/2)";
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), inOther, 80, YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();
        long takenOver = pullOne().id();
        controller.undo(bookId, takenOver);

        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).hasValueSatisfying(place -> {
            assertThat(place.undone()).isTrue();
            assertThat(place.cfi()).isEqualTo(inOther);
            assertThat(place.percent()).isEqualTo(80);
        });
    }

    @Test
    void leavesAReaderAloneThatStayedOpenWhileNothingHappened() {
        synced(PLACE);
        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).isEmpty();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), SOON);

        assertThat(stillOpenAt(cfi(EVEN_LATER), percent(EVEN_LATER))).as("after reading on there").isEmpty();
    }

    /** That undoes the sync as a whole, also the day that the book was finished. */
    @Test
    void stayNeedsNoPageSavedOfAReaderThatWasOpenDuringOneSync() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).as("before the sync").get().extracting(MoonReaderPlace::readerPlaceKept).isEqualTo(true);
        pullOne();

        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).as("after it").get().extracting(MoonReaderPlace::readerPlaceKept).isEqualTo(true);
    }

    /** It saves its page before it says so: Grimmory can have moved on more than once meanwhile. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stayKeepsThePageOfAReaderThatWasOpenDuringSeveralSyncs(boolean alsoTookOverTheLast) {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(EVEN_LATER, 35.7, SOON.plusSeconds(60));
        if (alsoTookOverTheLast) {
            pullOne();
        }
        assertThat(stillOpenAt(cfi(PLACE), percent(PLACE))).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.readerPlaceKept()).isFalse();
            assertThat(place.pagesSentToMoon()).isTrue();
        });
        grimmoryIsAt(cfi(PLACE), percent(PLACE), LATER_ON);

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(open()).isEmpty();
    }

    // ---- Jump ----

    @Test
    void jumpTakesOverMoonsPlace() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();

        assertThat(jump(EVEN_LATER)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED));
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(progress().getProgressPercent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
        assertThat(open()).isEmpty();
    }

    @Test
    void jumpWinsOverANewerPlaceInGrimmory() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), LATER_ON);

        jump(EVEN_LATER);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    @Test
    void jumpGoesToAPlaceThatWasLeftAlone() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();

        jump(START);

        assertThat(progress().getPositionData()).isEqualTo(cfi(START));
        assertThat(controller.getBookChoices(bookId).skipped()).isEmpty();
    }

    @Test
    void jumpWorksWithoutDrive() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        factory().failure = Problem.UNREACHABLE;

        assertThat(jump(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        factory().failure = null;
        assertThat(open()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    /** Nobody has seen the place where Moon+ is by now. */
    @Test
    void jumpIsOnlyAboutThePlaceThatWasShown() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        moonIsAt(FAR_BACK, 6, LATER_ON);

        jump(EVEN_LATER);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(open()).hasValueSatisfying(place -> assertThat(place.moonPlace()).isEqualTo(FAR_BACK));
        assertThat(jump(EVEN_LATER)).as("not asked about any more").isEmpty();
    }

    /** The reader went to the place without waiting any longer, and someone read on there. */
    @Test
    void aJumpThatTakesLongDoesNotGoBackFromWhatWasReadSince() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        MoonStore slow = mock(MoonStore.class, delegatesTo(store));
        doAnswer(call -> {
            grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
            return store.read(call.getArgument(0));
        }).when(slow).read("Ulysses.epub.po");
        factory().store = slow;

        assertThat(jump(LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.GRIMMORY_NEWER);

        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
    }

    /** The reader went there without waiting any longer, and saved the page it found. */
    @Test
    void aJumpThatTakesLongFindsTheReaderThere() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        assertThat(open()).hasValueSatisfying(place -> assertThat(place.ask()).isTrue());
        grimmoryIsAt(page(LATER, EVEN_LATER), percent(EVEN_LATER), SOON);

        assertThat(jump(LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.ALREADY_THERE);

        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(LATER);
    }

    @Test
    void aJumpCanBeUndone() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        long jump = jump(EVEN_LATER).getFirst().id();

        controller.undo(bookId, jump);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    // ---- Stay ----

    @Test
    void staySendsGrimmorysPlaceAndIsRemembered() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(open()).isEmpty();
    }

    @Test
    void stayIsRememberedAlsoWhenNothingIsSent() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.sentToMoon()).isFalse();
            assertThat(place.pagesSentToMoon()).isFalse();
        });

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT);

        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
        assertThat(open()).isEmpty();
        assertThat(pull()).isEmpty();
        moonIsAt(FAR_BACK, 6, LATER_ON);
        assertThat(open()).as("read on in Moon+").isPresent();
    }

    /** The reader opens every file of a book where the one read last is, and this file's own place isn't meant. */
    @Test
    void staySendsNoOldPlaceWhenAnotherFileWasReadLast() {
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY);
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), "epubcfi(/6/8!/4/2)", 80, YESTERDAY.plusSeconds(60));
        moonIsAt(PLACE, 33.8, NOW);
        link();
        assertThat(openAt("epubcfi(/6/8!/4/2)", 80f)).hasValueSatisfying(place -> {
            assertThat(place.ask()).isTrue();
            assertThat(place.sentToMoon()).isFalse();
        });

        assertThat(stay(PLACE)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT);
        assertThat(sync()).as("nor later").isEmpty();

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
    }

    /** As if nobody was asked: Moon+ is told with the next sync, and doesn't win it. */
    @Test
    void stayIsRememberedAlsoWhenDriveCannotBeReached() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        factory().failure = Problem.UNREACHABLE;

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.FAILED);

        factory().failure = null;
        assertThat(open()).isEmpty();
        assertThat(pull()).isEmpty();
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void stayIsSentAlsoWhenMoonWroteTheSamePlaceAgain() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        moonIsAt(EVEN_LATER, 35.8, LATER_ON);

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT, MoonSyncResult.APPLIED);

        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    /** Nobody has seen the place where Moon+ is by now. */
    @Test
    void stayIsOnlyAboutThePlaceThatWasShown() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        moonIsAt(FAR_BACK, 6, LATER_ON);

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT);

        assertThat(placeInMoon()).isEqualTo(FAR_BACK);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(open()).hasValueSatisfying(place -> assertThat(place.moonPlace()).isEqualTo(FAR_BACK));
    }

    /** The server was started again since it asked, or something else was synced. */
    @Test
    void stayLooksAtMoonWhenTheQuestionIsForgotten() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);

        assertThat(stay(FAR_BACK)).as("Moon+ isn't there").isEmpty();
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);

        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT, MoonSyncResult.APPLIED);
        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    /** A second reader that was left open. */
    @Test
    void stayDoesNotGoBackToAQuestionThatWasSettledSince() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        open();
        moonIsAt(FAR_BACK, 6, LATER_ON);
        pullOne();

        assertThat(stay(EVEN_LATER)).isEmpty();

        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(pull()).isEmpty();
        assertThat(open()).isEmpty();
    }

    @Test
    void stayChangesNothingWhenMoonsFileIsGone() {
        moonIsAt(PLACE, 33.8, NOW);
        link();
        store.remove("Ulysses.epub.po");

        assertThat(stay(PLACE)).isEmpty();
        assertThat(jump(PLACE)).isEmpty();
    }

    // ---- Switches, and what goes wrong ----

    @Test
    void withoutExactPlacesItGivesThePercentage() {
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);

        assertThat(open()).hasValueSatisfying(place -> {
            assertThat(place.cfi()).isNull();
            assertThat(place.percent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
        });
        jump(EVEN_LATER);
        assertThat(progress().getPositionData()).isNull();
        assertThat(progress().getProgressPercent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
    }

    @Test
    void aDryRunAsksEachTimeAndOnlyWritesDownTheAnswer() {
        synced(PLACE);
        settings.getRunning().setDryRun(true);
        saveSettings();
        moonIsAt(EVEN_LATER, 35.7, SOON);
        assertThat(open()).hasValueSatisfying(place -> assertThat(place.dryRun()).isTrue());

        assertThat(jump(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun).containsExactly(tuple(MoonSyncResult.APPLIED, true));
        assertThat(stay(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun)
                .containsExactly(tuple(MoonSyncResult.KEPT, true), tuple(MoonSyncResult.APPLIED, true));

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
        assertThat(open()).isPresent();
    }

    @Test
    void opensGrimmorysPlaceWhenDriveCannotBeReached() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        factory().failure = Problem.UNREACHABLE;

        assertThat(open()).isEmpty();
        assertThat(jump(EVEN_LATER)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.FAILED);

        factory().failure = null;
        assertThat(open()).as("not settled").isPresent();
    }

    // ---- Whom it asks ----

    @Test
    void saysWhetherToAskAndHowLongToWait() {
        settings.getRunning().setPullWaitSeconds(7);
        saveSettings();
        assertThat(controller.getReaderSync(bookId, bookFileId)).as("not linked, so it doesn't wait").isEqualTo(new MoonReaderSync(true, 0, false));
        synced(PLACE);
        factory().failure = Problem.UNREACHABLE;

        assertThat(controller.getReaderSync(bookId, bookFileId)).isEqualTo(new MoonReaderSync(true, 7, false));
        assertThat(controller.getReaderSync(bookId, addAnotherFile(BookFileType.AZW3))).as("not linked").isEqualTo(new MoonReaderSync(true, 0, false));

        settings.getProgress().setEnabled(false);
        saveSettings();
        assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isFalse();
        settings.getProgress().setEnabled(true);
        settings.getConnection().setEnabled(false);
        saveSettings();
        assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isFalse();
    }

    /** Admins may sync the linked user's book from its page, but what they read themselves has nothing to do with Moon+. */
    @Test
    void onlyAsksTheLinkedUser() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);

        for (boolean admin : List.of(false, true)) {
            signIn(otherUserId, admin);
            assertThat(controller.getReaderSync(bookId, bookFileId).synced()).isFalse();
            assertThat(openAt(cfi(PLACE), percent(PLACE))).isEmpty();
            assertThat(jump(EVEN_LATER)).isEmpty();
            assertThat(stay(EVEN_LATER)).isEmpty();
        }

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
    }

    @Test
    void saysNothingWhileSyncIsOff() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        settings.getConnection().setEnabled(false);
        saveSettings();

        assertThat(open()).isEmpty();
        assertThat(jump(EVEN_LATER)).isEmpty();
        assertThat(stay(EVEN_LATER)).isEmpty();
    }

    @Test
    void nobodyIsAskedAboutABookTheyCannotOpen() {
        synced(PLACE);
        transactionTemplate.executeWithoutResult(_ -> userRepository.findById(userId).orElseThrow().getLibraries().clear());
        signIn(userId, false);

        assertThatThrownBy(() -> controller.getReaderSync(bookId, bookFileId)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> openAt(null, null)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> jump(PLACE)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> stay(PLACE)).isInstanceOf(APIException.class);
    }

    // ---- Steps ----

    /** At the place that Grimmory has. */
    private Optional<MoonReaderPlace> open() {
        return openAt(progress().getPositionData(), progress().getProgressPercent());
    }

    private Optional<MoonReaderPlace> openAt(String cfi, Float percent) {
        return controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi, null, percent, false));
    }

    private Optional<MoonReaderPlace> stillOpenAt(String cfi, Float percent) {
        return controller.openReader(bookId, bookFileId, new MoonReaderOpening(cfi, null, percent, true));
    }

    /** @return the page that a reader saved at a place of Moon+'s, before that was undone */
    private String undonePage() {
        synced(PLACE);
        moonIsAt(EVEN_LATER, 35.7, SOON);
        long takenOver = pullOne().id();
        String page = page(EVEN_LATER, "15@0#37500");
        grimmoryIsAt(page, percent(EVEN_LATER), SOON.plusSeconds(60));
        controller.undo(bookId, takenOver);
        return page;
    }

    private List<MoonSyncHistoryEntry> jump(String moonPlace) {
        return controller.jumpToMoon(bookId, bookFileId, moonPlace);
    }

    private List<MoonSyncHistoryEntry> stay(String moonPlace) {
        return controller.stayInGrimmory(bookId, bookFileId, moonPlace);
    }

    private String placeInMoon() {
        return MoonPlace.keyOf((MoonPosition.Epub) MoonPosition.parse(new String(store.read("Ulysses.epub.po").orElseThrow(), UTF_8)));
    }
}
