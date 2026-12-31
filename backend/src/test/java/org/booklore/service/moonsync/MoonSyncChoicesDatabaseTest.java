package org.booklore.service.moonsync;

import org.booklore.exception.APIException;
import org.booklore.model.dto.moonsync.MoonSyncChoices;
import org.booklore.model.dto.moonsync.MoonSyncHistoryEntry;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.MoonSyncDirection;
import org.booklore.model.enums.MoonSyncResult;
import org.booklore.model.enums.ReadStatus;
import org.booklore.model.enums.ResetProgressType;
import org.booklore.service.moonsync.position.format.MoonPosition;
import org.booklore.service.moonsync.store.MoonStoreException.Problem;
import org.booklore.test.DatabaseTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** What someone decides on a book's page: which side to keep when Moon+'s was left alone, and to undo a sync. */
@DatabaseTest
class MoonSyncChoicesDatabaseTest extends MoonSyncDatabaseTest {

    @BeforeEach
    void sendToMoon() {
        settings.getProgress().getExactToMoon().setEpub(true);
        saveSettings();
    }

    // ---- What was left alone ----

    @Test
    void whatWasLeftAloneStaysUpForDecision() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        MoonSyncHistoryEntry skipped = pullOne();

        assertThat(sync()).isEmpty();
        assertThat(pull()).isEmpty();

        assertThat(choices().skipped()).singleElement().satisfies(entry -> {
            assertThat(entry.id()).isEqualTo(skipped.id());
            assertThat(entry.result()).isEqualTo(MoonSyncResult.BACKWARDS);
            assertThat(entry.grimmoryPercent()).isCloseTo(percent(PLACE), within(0.06f));
        });
    }

    @Test
    void usesMoonsPositionWhenAsked() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();

        assertThat(controller.useMoon(bookId, skipped)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.APPLIED));

        assertThat(progress().getPositionData()).isEqualTo(cfi(START));
        assertThat(choices().skipped()).isEmpty();
        assertThat(sync()).isEmpty();
        assertThat(controller.useMoon(bookId, skipped)).as("only once").isEmpty();
    }

    @Test
    void anOldPositionCanBeMeantToo() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        MoonSyncHistoryEntry skipped = pullOne();
        assertThat(skipped.result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped.id());

        controller.useMoon(bookId, skipped.id());

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(choices().skipped()).isEmpty();
        moonIsAt(EVEN_LATER, 35.7, TOMORROW);
        assertThat(pullOne().result()).as("goes on from there").isEqualTo(MoonSyncResult.APPLIED);
    }

    @Test
    void keepsGrimmorysPositionWhenAskedAndSendsIt() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();

        assertThat(controller.keepGrimmory(bookId, skipped)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(choices().skipped()).isEmpty();
        assertThat(sync()).isEmpty();
    }

    @Test
    void keepsGrimmorysPositionWithoutSendingItWhenThatIsOff() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(START, 0, SOON);

        assertThat(controller.keepGrimmory(bookId, pullOne().id())).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.KEPT);

        assertThat(placeInMoon()).isEqualTo(START);
        assertThat(choices().skipped()).isEmpty();
        assertThat(pull()).isEmpty();
    }

    @Test
    void readingOnInEitherSettlesIt() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(choices().skipped()).isEmpty();

        moonIsAt(PLACE, 33.8, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        moonIsAt(EVEN_LATER, 35.7, TOMORROW.plusSeconds(60));
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(choices().skipped()).isEmpty();
    }

    @Test
    void moonGoingBackToWhereItWasSettlesAnOldPosition() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);

        moonIsAt(LATER, 34.3, TOMORROW);

        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).isEmpty();
    }

    /** It writes a position again without anyone reading. */
    @Test
    void moonWritingThePositionThatWasLeftAloneAgainDoesNotSettleIt() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();

        moonIsAt(START, 0.1, LATER_ON);

        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped);
    }

    @Test
    void aChoiceStillHoldsAfterMoonWroteTheSamePositionAgain() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        long skipped = pullOne().id();
        moonIsAt(PLACE, 33.9, TOMORROW);

        assertThat(controller.useMoon(bookId, skipped)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    /** Someone read on in Moon+ while the page was open. */
    @Test
    void usingMoonsPositionMeansWhereItIsByNow() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        moonIsAt(LATER, 34.3, LATER_ON);

        assertThat(controller.useMoon(bookId, skipped)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.APPLIED);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(choices().skipped()).isEmpty();
    }

    @Test
    void keepingGrimmorysPositionHoldsAlsoWhenMoonHasMovedOn() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        moonIsAt(FAR_BACK, 6, LATER_ON);

        assertThat(controller.keepGrimmory(bookId, skipped)).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.KEPT), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(PLACE);
        assertThat(sync()).isEmpty();
    }

    /** Reviewed: the page named the old position, and its button took over the start. */
    @Test
    void thePageNamesThePlaceThatItsButtonTakesOver() {
        synced(FAR_BACK);
        moonIsAt(PLACE, 33.8, SOON);
        pullOne();
        moonIsAt(START, 0, LATER_ON);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.BACKWARDS);
        moonIsAt(FAR_BACK, 6, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);
        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::moonPlace).containsExactly(FAR_BACK);
        moonIsAt(START, 0, TOMORROW.plusSeconds(60));
        pull();

        MoonSyncHistoryEntry offered = choices().skipped().getFirst();
        assertThat(offered.moonPlace()).isEqualTo(START);
        controller.useMoon(bookId, offered.id());

        assertThat(progress().getPositionData()).isEqualTo(cfi(START));
    }

    @Test
    void readingOnHereSettlesItAlsoWhenNothingIsSent() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();
        grimmoryIsAt(page(PLACE, "15@0#26000"), percent("15@0#26000"), LATER_ON);
        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).as("only opened").hasSize(1);

        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).isEmpty();

        moonIsAt(START, 0.1, TOMORROW);
        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).as("nobody has read on in Moon+").isEmpty();
    }

    /** Reviewed: as an old position it was written over by the next sync, and nobody was asked. */
    @Test
    void theStartOfTheBookIsLeftAloneAndUnwrittenAlsoWhenMoonWasThereOnce() {
        synced(START);
        moonIsAt(PLACE, 33.8, SOON);
        pullOne();
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);

        moonIsAt(START, 0, TOMORROW);
        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.BACKWARDS);
        long skipped = choices().skipped().getFirst().id();
        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(START);

        controller.keepGrimmory(bookId, skipped);
        assertThat(placeInMoon()).isEqualTo(LATER);
        moonIsAt(START, 0, TOMORROW.plusSeconds(60));
        assertThat(sync()).as("reset once more").extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.BACKWARDS);
        assertThat(placeInMoon()).isEqualTo(START);
        assertThat(choices().skipped()).hasSize(1);
    }

    /** Reviewed: Sync now sent the older place of Grimmory's, and the question was gone. */
    @Test
    void nothingIsSentWhileThePageAsks() {
        synced(FAR_BACK);
        moonIsAt(PLACE, 33.8, SOON);
        pullOne();
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);
        moonIsAt(FAR_BACK, 6, TOMORROW);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.STALE);
        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(FAR_BACK);
        assertThat(choices().skipped()).hasSize(1);

        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), TOMORROW.plusSeconds(60));
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(placeInMoon()).isEqualTo(EVEN_LATER);
        assertThat(choices().skipped()).isEmpty();
    }

    /** The history keeps 90 days, and without its entry the page can't ask. */
    @Test
    void aQuestionThatIsForgottenHoldsNothingUp() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        historyRepository.deleteById(skipped);
        grimmoryIsAt(cfi(LATER), percent(LATER), LATER_ON);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
    }

    @Test
    void readingOnHereSettlesItAlsoWhenMoonWroteItAgain() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        pullOne();
        moonIsAt(START, 0.1, LATER_ON);
        grimmoryIsAt(cfi(LATER), percent(LATER), TOMORROW);

        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(choices().skipped()).isEmpty();
    }

    @Test
    void aResetIsNoReadingOnThatIsSent() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        pullOne();
        readingProgressService.resetProgress(List.of(bookId), ResetProgressType.BOOKLORE);
        assertThat(sync()).isEmpty();
        grimmoryIsAt(cfi(START), 0, TOMORROW);

        assertThat(sync()).isEmpty();

        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    @Test
    void saysSoWhenMoonsFileCannotBeReadForAChoice() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        store.write("Ulysses.epub.po", "half a pos".getBytes(UTF_8));

        assertThat(controller.useMoon(bookId, skipped)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNREADABLE);
        assertThat(controller.keepGrimmory(bookId, skipped)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNREADABLE);

        assertThat(choices().skipped()).hasSize(1);
    }

    /** The newest place won already, whether it is sent or not. */
    @Test
    void anOldPositionIsNotUpForDecisionWhenSomeoneReadOnHereSince() {
        settings.getProgress().getExactToMoon().setEpub(false);
        saveSettings();
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(PLACE, 33.8, LATER_ON);
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON.plusSeconds(60));

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);

        assertThat(choices().skipped()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));
        assertThat(pull()).isEmpty();
    }

    @Test
    void theStartOfTheBookIsLeftAloneWhenAnotherFileWasReadFurther() {
        long azw3 = addAnotherFile(BookFileType.AZW3);
        grimmoryIsAt(azw3, "epubcfi(/6/8!/4/2)", 80, YESTERDAY);
        moonIsAt(START, 0, NOW);
        link();

        MoonSyncHistoryEntry skipped = pullOne();

        assertThat(skipped.result()).isEqualTo(MoonSyncResult.BACKWARDS);
        assertThat(skipped.grimmoryPercent()).as("what the book's page shows").isEqualTo(80);
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped.id());

        grimmoryIsAt(azw3, "epubcfi(/6/10!/4/2)", 85, SOON);
        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).as("read on in the other file").isEmpty();
    }

    /** The place in the other file is the newer one, and stays the book's. */
    @Test
    void theStartOfTheBookIsNoLossWhenAnotherFileWasReadSince() {
        long azw3 = addAnotherFile(BookFileType.AZW3);
        grimmoryIsAt(azw3, "epubcfi(/6/8!/4/2)", 80, SOON);
        moonIsAt(START, 0, NOW);
        link();

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
    }

    @Test
    void keepsGrimmorysPositionAlsoWhenMoonsIsGone() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        store.remove("Ulysses.epub.po");

        assertThat(controller.useMoon(bookId, skipped)).isEmpty();
        assertThat(choices().skipped()).hasSize(1);
        assertThat(controller.keepGrimmory(bookId, skipped)).singleElement().satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.KEPT);
            assertThat(entry.grimmoryPercent()).isCloseTo(percent(PLACE), within(0.06f));
        });

        assertThat(choices().skipped()).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        moonIsAt(START, 0, LATER_ON);
        pull();
        assertThat(progress().getPositionData()).as("nobody has read on in Moon+").isEqualTo(cfi(PLACE));
    }

    /** It saves the place it was opened at, which is no reading on. */
    @Test
    void aReaderOpenedBeforeThePullDoesNotSettleIt() {
        synced(PLACE);
        moonIsAt(LATER, 34.3, SOON);
        pullOne();
        moonIsAt(CHAPTER_START, 32.6, LATER_ON);
        pullOne();
        moonIsAt(LATER, 34.3, TOMORROW);
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.STALE);

        grimmoryIsAt(cfi(LATER), percent(LATER), TOMORROW.plusSeconds(60));

        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).hasSize(1);
    }

    @Test
    void aChoiceStaysOpenWhenDriveCannotBeReached() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        factory().failure = Problem.UNREACHABLE;

        assertThat(controller.useMoon(bookId, skipped)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.FAILED);

        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped);
    }

    // ---- Undoing ----

    @Test
    void goesBackToBeforeTheLastSync() {
        bothWereAtTheSamePlace();
        String page = page(LATER, EVEN_LATER);
        grimmoryIsAt(page, percent(EVEN_LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        long takenOver = pullOne().id();
        assertThat(choices().undoable()).extracting(MoonSyncHistoryEntry::id).containsExactly(takenOver);

        assertThat(controller.undo(bookId, takenOver)).first().satisfies(entry -> {
            assertThat(entry.result()).isEqualTo(MoonSyncResult.UNDONE);
            assertThat(entry.grimmoryPercent()).isCloseTo(percent(FAR_BACK), within(0.06f));
            assertThat(entry.incomingPercent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
        });

        assertThat(progress().getPositionData()).isEqualTo(page);
        assertThat(progress().getProgressPercent()).isCloseTo(percent(EVEN_LATER), within(0.06f));
        assertThat(bookProgress().getEpubProgress()).isEqualTo(page);
        assertThat(choices().undoable()).isEmpty();
        assertThat(controller.undo(bookId, takenOver)).as("only once").isEmpty();
        assertThat(pull()).as("Moon+'s position isn't taken over again").isEmpty();
    }

    @Test
    void undoingTellsMoon() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();

        assertThat(controller.undo(bookId, pullOne().id())).extracting(MoonSyncHistoryEntry::direction, MoonSyncHistoryEntry::result)
                .containsExactly(tuple(MoonSyncDirection.TO_GRIMMORY, MoonSyncResult.UNDONE), tuple(MoonSyncDirection.TO_MOON, MoonSyncResult.APPLIED));

        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(sync()).isEmpty();
    }

    @Test
    void undoingWorksWithoutDriveAndMoonIsToldLater() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        long takenOver = pullOne().id();
        factory().failure = Problem.UNREACHABLE;

        assertThat(controller.undo(bookId, takenOver)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE, MoonSyncResult.FAILED);
        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));

        factory().failure = null;
        assertThat(sync()).extracting(MoonSyncHistoryEntry::direction).containsExactly(MoonSyncDirection.TO_MOON);
        assertThat(placeInMoon()).isEqualTo(LATER);
    }

    /** Nobody has looked at that yet, so it isn't written over, and an undo doesn't look for news either. */
    @Test
    void undoingLeavesAloneWhatMoonWroteSince() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        long takenOver = pullOne().id();
        moonIsAt(CHAPTER_START, 32.6, SOON);

        assertThat(controller.undo(bookId, takenOver)).extracting(MoonSyncHistoryEntry::result).containsExactly(MoonSyncResult.UNDONE);

        assertThat(progress().getPositionData()).isEqualTo(cfi(LATER));
        assertThat(placeInMoon()).isEqualTo(CHAPTER_START);
    }

    @Test
    void readingOnInMoonAfterAnUndoCountsAgain() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        controller.undo(bookId, pullOne().id());

        moonIsAt(CHAPTER_START, 32.6, TOMORROW);

        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);
        assertThat(choices().undoable()).hasSize(1);
    }

    @Test
    void onlyTheLastSyncCanBeUndoneAlsoAfterReadingOnHere() {
        synced(PLACE);
        long first = choices().undoable().getFirst().id();
        moonIsAt(LATER, 34.3, SOON);
        long second = pullOne().id();
        grimmoryIsAt(cfi(EVEN_LATER), percent(EVEN_LATER), LATER_ON);
        sync();

        assertThat(controller.undo(bookId, first)).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(cfi(EVEN_LATER));

        assertThat(controller.undo(bookId, second)).extracting(MoonSyncHistoryEntry::result).contains(MoonSyncResult.UNDONE);
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
    }

    @Test
    void undoingTheEndOfTheBookMakesItUnfinished() {
        bothWereAtTheSamePlace();
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(EVEN_LATER, 100, NOW);
        link();
        long takenOver = pullOne().id();
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        assertThat(bookProgress().getDateFinished()).isNotNull();
        // The phone opens and closes the book.
        moonIsAt(EVEN_LATER, 100, LATER_ON);
        assertThat(pull()).isEmpty();

        controller.undo(bookId, takenOver);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        assertThat(bookProgress().getDateFinished()).isNull();
    }

    @Test
    void undoingLeavesTheDayAnEarlierReadingFinished() {
        Instant finished = NOW.minus(Duration.ofDays(30));
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        transactionTemplate.executeWithoutResult(_ -> bookProgress().setDateFinished(finished));
        moonIsAt(EVEN_LATER, 100, NOW);
        link();

        controller.undo(bookId, pullOne().id());

        assertThat(bookProgress().getDateFinished()).isCloseTo(finished, within(Duration.ofSeconds(1)));
    }

    @Test
    void undoingBringsBackTheStatusTheBookHad() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY.minusSeconds(60));
        setStatus(ReadStatus.PAUSED, YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        long takenOver = pullOne().id();
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);

        controller.undo(bookId, takenOver);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.PAUSED);
    }

    @Test
    void undoingLeavesAStatusThatWasSetSince() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        long takenOver = pullOne().id();
        setStatus(ReadStatus.ABANDONED, TOMORROW);

        controller.undo(bookId, takenOver);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.ABANDONED);
    }

    @Test
    void undoingLeavesTheBookToAnotherFileThatWasReadSince() {
        long pdf = addAnotherFile(BookFileType.PDF);
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        long takenOver = pullOne().id();
        grimmoryIsAt(pdf, "12", 100, LATER_ON);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);

        controller.undo(bookId, takenOver);

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        verify(hardcover, never()).syncProgressToHardcover(anyLong(), anyFloat(), eq(userId));
    }

    @Test
    void undoingBringsBackAnotherFileThatWasReadLast() {
        bothWereAtTheSamePlace();
        long azw3 = addAnotherFile(BookFileType.AZW3);
        String there = "epubcfi(/6/8!/4/2)";
        grimmoryIsAt(cfi(FAR_BACK), percent(FAR_BACK), YESTERDAY.minusSeconds(60));
        grimmoryIsAt(azw3, there, 80, YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();
        MoonSyncHistoryEntry takenOver = pullOne();
        assertThat(takenOver.grimmoryPercent()).as("what the book's page showed").isEqualTo(80);
        assertThat(bookProgress().getEpubProgressPercent()).isCloseTo(percent(PLACE), within(0.06f));

        assertThat(controller.undo(bookId, takenOver.id())).first().satisfies(entry -> assertThat(entry.incomingPercent()).isEqualTo(80));

        assertThat(progress().getPositionData()).isEqualTo(cfi(FAR_BACK));
        assertThat(progress().getLastReadTime()).isCloseTo(YESTERDAY.minusSeconds(60), within(Duration.ofSeconds(1)));
        assertThat(lastRead().getBookFile().getId()).isEqualTo(azw3);
        assertThat(bookProgress().getEpubProgress()).isEqualTo(there);
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        verify(hardcover).syncProgressToHardcover(bookId, 80f, userId);
    }

    @Test
    void undoingLeavesABookReadThatWasFinishedInAnotherFile() {
        long azw3 = addAnotherFile(BookFileType.AZW3);
        grimmoryIsAt(azw3, "epubcfi(/6/8!/4/2)", 100, YESTERDAY);
        Instant finished = bookProgress().getDateFinished();
        moonIsAt(PLACE, 33.8, NOW);
        link();

        controller.undo(bookId, pullOne().id());

        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).as("never read").isEmpty();
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(100);
        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READ);
        assertThat(bookProgress().getDateFinished()).isEqualTo(finished).isNotNull();
        assertThat(pull()).isEmpty();
    }

    @Test
    void undoingForgetsThatTheBookWasFinishedHereSince() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        long takenOver = pullOne().id();
        grimmoryIsAt(cfi(EVEN_LATER), 100, LATER_ON);
        assertThat(bookProgress().getDateFinished()).isNotNull();

        controller.undo(bookId, takenOver);

        assertThat(bookProgress().getReadStatus()).isEqualTo(ReadStatus.READING);
        assertThat(bookProgress().getDateFinished()).isNull();
    }

    @Test
    void undoingLeavesADayThatWasSetByHandSince() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        moonIsAt(LATER, 34.3, NOW);
        link();
        long takenOver = pullOne().id();
        transactionTemplate.executeWithoutResult(_ -> bookProgress().setDateFinished(LATER_ON));

        controller.undo(bookId, takenOver);

        assertThat(bookProgress().getDateFinished()).isCloseTo(LATER_ON, within(Duration.ofSeconds(1)));
    }

    @Test
    void undoingDoesNotSendTheStartOfABookThatWasOnlyOpenedHere() {
        grimmoryIsAt(cfi(START), 0, YESTERDAY);
        synced(PLACE);

        controller.undo(bookId, choices().undoable().getFirst().id());

        assertThat(progress().getPositionData()).isEqualTo(cfi(START));
        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    @Test
    void whatWasDecidedAndUndoneIsNotAskedAgain() {
        grimmoryIsAt(addAnotherFile(BookFileType.AZW3), "epubcfi(/6/8!/4/2)", 80, YESTERDAY);
        moonIsAt(START, 0, NOW);
        link();
        controller.useMoon(bookId, pullOne().id());
        controller.undo(bookId, choices().undoable().getFirst().id());

        moonIsAt(START, 0.1, SOON);

        assertThat(pull()).isEmpty();
        assertThat(choices().skipped()).isEmpty();
        assertThat(bookProgress().getEpubProgressPercent()).isEqualTo(80);
    }

    /** Before V100 a book had one place, and no file its own. */
    @Test
    void aPlaceFromBeforeFilesHadTheirOwnCounts() {
        grimmoryIsAt(cfi(PLACE), percent(PLACE), YESTERDAY);
        transactionTemplate.executeWithoutResult(_ -> {
            progressRepository.delete(progress());
            bookProgress().setLastReadTime(YESTERDAY);
        });
        moonIsAt(START, 0, NOW);
        link();

        MoonSyncHistoryEntry skipped = pullOne();
        assertThat(skipped.result()).isEqualTo(MoonSyncResult.BACKWARDS);
        controller.useMoon(bookId, skipped.id());
        assertThat(progress().getPositionData()).isEqualTo(cfi(START));

        controller.undo(bookId, choices().undoable().getFirst().id());
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(bookProgress().getEpubProgress()).isEqualTo(cfi(PLACE));
    }

    /** The start of the book would send the phone back there. */
    @Test
    void aBookThatWasNotReadHereIsUnreadAgainWithoutTellingMoon() {
        synced(PLACE);

        controller.undo(bookId, choices().undoable().getFirst().id());

        assertThat(progressRepository.findByUserIdAndBookFileId(userId, bookFileId)).isEmpty();
        assertThat(bookProgress().getEpubProgress()).isNull();
        assertThat(bookProgress().getEpubProgressPercent()).isNull();
        assertThat(bookProgress().getLastReadTime()).isNull();
        assertThat(bookProgress().getReadStatus()).isNull();
        assertThat(sync()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(PLACE);
    }

    @Test
    void addingTheExactPlaceIsNothingToUndo() {
        bothWereAtTheSamePlace();
        settings.getProgress().getExactToGrimmory().setEpub(false);
        saveSettings();
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(FAR_BACK, 6, NOW);
        link();
        long takenOver = pullOne().id();
        settings.getProgress().getExactToGrimmory().setEpub(true);
        saveSettings();
        assertThat(pullOne().result()).isEqualTo(MoonSyncResult.APPLIED);

        assertThat(choices().undoable()).extracting(MoonSyncHistoryEntry::id).containsExactly(takenOver);
    }

    @Test
    void undoingSettlesWhatWasLeftAloneSince() {
        grimmoryIsAt(cfi(LATER), percent(LATER), YESTERDAY);
        moonIsAt(PLACE, 33.8, NOW);
        link();
        long takenOver = pullOne().id();
        moonIsAt(START, 0, SOON);
        pullOne();

        controller.undo(bookId, takenOver);

        assertThat(choices().skipped()).isEmpty();
        assertThat(placeInMoon()).isEqualTo(LATER);
        assertThat(sync()).isEmpty();
    }

    // ---- Who and how ----

    @Test
    void aDryRunOnlySaysWhatAChoiceWouldDo() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        long takenOver = choices().undoable().getFirst().id();
        settings.getRunning().setDryRun(true);
        saveSettings();

        assertThat(allOf(controller.useMoon(bookId, skipped), controller.keepGrimmory(bookId, skipped), controller.undo(bookId, takenOver)))
                .extracting(MoonSyncHistoryEntry::result, MoonSyncHistoryEntry::dryRun)
                .containsExactly(tuple(MoonSyncResult.APPLIED, true), tuple(MoonSyncResult.KEPT, true), tuple(MoonSyncResult.APPLIED, true),
                        tuple(MoonSyncResult.UNDONE, true));

        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));
        assertThat(placeInMoon()).isEqualTo(START);
        assertThat(choices().skipped()).extracting(MoonSyncHistoryEntry::id).containsExactly(skipped);
        assertThat(choices().undoable()).extracting(MoonSyncHistoryEntry::id).containsExactly(takenOver);
    }

    @Test
    void onlyTheLinkedUserAndAdminsChoose() {
        synced(PLACE);
        moonIsAt(START, 0, SOON);
        long skipped = pullOne().id();
        long takenOver = choices().undoable().getFirst().id();

        signIn(otherUserId, false);
        assertThat(choices()).isEqualTo(MoonSyncChoices.NONE);
        assertThat(controller.useMoon(bookId, skipped)).isEmpty();
        assertThat(controller.keepGrimmory(bookId, skipped)).isEmpty();
        assertThat(controller.undo(bookId, takenOver)).isEmpty();
        assertThat(progress().getPositionData()).isEqualTo(cfi(PLACE));

        signIn(otherUserId, true);
        assertThat(controller.useMoon(bookId, skipped)).hasSize(1);
        assertThat(progress().getPositionData()).as("the linked user's").isEqualTo(cfi(START));
    }

    @Test
    void nobodyChoosesForABookTheyCannotOpen() {
        synced(PLACE);
        long takenOver = choices().undoable().getFirst().id();
        transactionTemplate.executeWithoutResult(_ -> userRepository.findById(userId).orElseThrow().getLibraries().clear());

        signIn(userId, false);
        assertThatThrownBy(() -> controller.getBookChoices(bookId)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.useMoon(bookId, takenOver)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.keepGrimmory(bookId, takenOver)).isInstanceOf(APIException.class);
        assertThatThrownBy(() -> controller.undo(bookId, takenOver)).isInstanceOf(APIException.class);
    }

    // ---- Steps ----

    private MoonSyncChoices choices() {
        return controller.getBookChoices(bookId);
    }

    /** That is the file whose progress the book's page shows. */
    private UserBookFileProgressEntity lastRead() {
        return readingProgressService.fetchUserFileProgress(userId, Set.of(bookId)).get(bookId);
    }

    private String placeInMoon() {
        MoonPosition.Epub position = (MoonPosition.Epub) MoonPosition.parse(new String(store.read("Ulysses.epub.po").orElseThrow(), UTF_8));
        return position.chapter() + "@" + position.split() + "#" + position.offset();
    }

    @SafeVarargs
    private static List<MoonSyncHistoryEntry> allOf(List<MoonSyncHistoryEntry>... entries) {
        return Stream.of(entries).flatMap(List::stream).toList();
    }
}
